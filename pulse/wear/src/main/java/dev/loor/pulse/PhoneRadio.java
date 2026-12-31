package dev.loor.pulse;

import android.Manifest;
import android.bluetooth.*;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import dev.loor.brand.WatchPipe;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Only for an existing BodyReadout phone pairing. The Bluetooth bond is a route,
 * never proof of the identity of the application on the other end. */
final class PhoneRadio {
    private static final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor();
    private static volatile BluetoothDevice last;
    static boolean permitted(Context c){
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;
    }
    record Session(SSLSocket socket,long offset,long trip) {}

    static Session authenticate(Socket raw,SSLContext tls,String token,boolean workout)throws Exception{
        return authenticate(raw,tls,token,workout,false);
    }
    static Session authenticate(Socket raw,SSLContext tls,String token,boolean workout,boolean night)throws Exception{
        var socket=(SSLSocket)tls.getSocketFactory().createSocket(raw,"pulse.local",WifiLink.PORT,true);
        var params=socket.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS");
        if(workout)params.setApplicationProtocols(new String[]{WorkoutScreen.PROTOCOL});
        else if(night)params.setApplicationProtocols(new String[]{NightBlock.PROTOCOL});
        socket.setSSLParameters(params);
        socket.startHandshake();
        long sent=System.currentTimeMillis();
        socket.getOutputStream().write((token+"\n").getBytes(StandardCharsets.US_ASCII));
        if(socket.getInputStream().read()!=1)throw new IOException();
        long offset=0,trip=-1;
        if(workout&&WorkoutScreen.PROTOCOL.equals(socket.getApplicationProtocol())){
            long time=new DataInputStream(socket.getInputStream()).readLong();
            long received=System.currentTimeMillis();
            offset=WorkoutScreen.offset(sent,received,time);
            if(time-(sent+(received-sent)/2)==offset&&received>=sent&&received-sent<=1500)trip=received-sent;
        }
        return new Session(socket,offset,trip);
    }

    @android.annotation.SuppressLint("MissingPermission")
    static boolean candidate(BluetoothDevice peer){
        if(peer.getBondState()!=BluetoothDevice.BOND_BONDED||peer.getType()==BluetoothDevice.DEVICE_TYPE_LE)return false;
        var type=peer.getBluetoothClass();
        return type==null||type.getMajorDeviceClass()==BluetoothClass.Device.Major.PHONE
                ||type.getMajorDeviceClass()==BluetoothClass.Device.Major.UNCATEGORIZED;
    }
    @android.annotation.SuppressLint("MissingPermission")
    static Session open(Context c,UUID channel,String cert,String token,boolean workout){
        if(!permitted(c)||!Look.toPhone(c)||cert.isEmpty()||token.isEmpty())return null;
        try{
            var adapter=c.getSystemService(BluetoothManager.class).getAdapter();
            if(adapter==null||!adapter.isEnabled())return null;
            var phones=new ArrayList<BluetoothDevice>();
            for(var peer:adapter.getBondedDevices())if(candidate(peer))phones.add(peer);
            BluetoothDevice preferred=last;
            if(preferred!=null&&phones.remove(preferred))phones.add(0,preferred);
            long until=SystemClock.elapsedRealtime()+10000;
            for(var peer:phones){
                long remaining=until-SystemClock.elapsedRealtime();
                if(remaining<=0)break;
                BluetoothSocket bt;
                try{bt=peer.createRfcommSocketToServiceRecord(channel);}
                catch(IOException e){continue;}
                var timer=clock.schedule(()->close(bt),Math.min(remaining,7000),TimeUnit.MILLISECONDS);
                Socket raw=null;
                try{
                    bt.connect();
                    raw=WatchPipe.client(bt,bt.getInputStream(),bt.getOutputStream());
                    raw.setSoTimeout(6000);
                    var session=authenticate(raw,WifiLink.context(cert),token,workout,channel.equals(WatchPipe.STREAM));
                    if(!timer.cancel(false))throw new IOException();
                    last=peer;
                    return session;
                }catch(Exception e){
                    timer.cancel(false);
                    close(bt);
                    if(raw!=null)close(raw);
                }
            }
        }catch(Exception ignored){ /* Wi-Fi remains usable without a Bluetooth grant. */ }
        return null;
    }
    private static void close(Closeable c){
        try{c.close();}catch(IOException ignored){}
    }
}
