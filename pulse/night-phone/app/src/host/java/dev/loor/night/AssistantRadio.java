package dev.loor.night;

import android.Manifest;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.ParcelUuid;
import dev.loor.brand.WatchPipe;
import java.io.*;
import java.net.*;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Carry opaque TLS over LE credit-based channels. No identity or records in discovery. */
final class AssistantRadio implements Closeable {
    // CoreBluetooth may omit scan response service data. Keep the dynamic PSM
    // in the final byte of the primary 128-bit service UUID.
    private static final java.util.UUID BASE=java.util.UUID.fromString("3fb41c2b-d9ad-44f3-a406-e355b030ca00");
    private final Set<Closeable> sockets=ConcurrentHashMap.newKeySet();
    private final BluetoothAdapter adapter;
    private final int port;
    private final Thread worker;
    private volatile boolean closed,ready;
    volatile int channel;
    volatile int connections;

    static boolean permitted(Context c){
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)==PackageManager.PERMISSION_GRANTED
            && c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;
    }
    AssistantRadio(Context context,int port){
        this.port=port;
        adapter=context.getSystemService(BluetoothManager.class).getAdapter();
        worker=new Thread(this::listen,"Mac Bluetooth");
        if(adapter!=null)worker.start();
    }
    boolean ready(){return ready&&!closed;}
    private void track(Closeable socket)throws IOException{
        sockets.add(socket);
        if(closed){
            sockets.remove(socket);
            socket.close();
            throw new IOException();
        }
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void listen(){
        while(!closed){
            try{
                BluetoothLeAdvertiser advertiser=adapter.getBluetoothLeAdvertiser();
                if(advertiser==null)throw new IOException();
                // TLS authenticates the phone before the Mac sends its token. LE bonding is optional.
                try(BluetoothServerSocket server=adapter.listenUsingInsecureL2capChannel()){
                    int psm=server.getPsm();
                    if(psm<128||psm>255)throw new IOException();
                    channel=psm;
                    track(server);
                    var callback=new AdvertiseCallback(){
                        public void onStartSuccess(AdvertiseSettings settings){if(sockets.contains(server))ready=true;}
                        public void onStartFailure(int error){try{server.close();}catch(IOException ignored){}}
                    };
                    try{
                        var options=new AdvertiseSettings.Builder().setConnectable(true)
                            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).build();
                        var id=new ParcelUuid(new java.util.UUID(BASE.getMostSignificantBits(),
                            BASE.getLeastSignificantBits()|psm));
                        var data=new AdvertiseData.Builder().addServiceUuid(id).build();
                        advertiser.startAdvertising(options,data,callback);
                        while(!closed){
                            BluetoothSocket peer=server.accept();
                            if(sockets.size()>=5){peer.close();continue;}
                            track(peer);
                            connections++;
                            Socket local=new Socket();
                            try{
                                local.connect(new InetSocketAddress("127.0.0.1",port),1500);
                                WatchPipe.bridge(()->{sockets.remove(peer);peer.close();},
                                    peer.getInputStream(),peer.getOutputStream(),local);
                            }catch(IOException|RuntimeException e){
                                sockets.remove(peer);
                                local.close();
                                peer.close();
                            }
                        }
                    }finally{
                        sockets.remove(server);
                        ready=false;
                        advertiser.stopAdvertising(callback);
                    }
                }
            }catch(IOException|RuntimeException ignored){/* Retry when Bluetooth returns. */}
            if(!closed)try{Thread.sleep(5000);}catch(InterruptedException e){return;}
        }
    }
    public void close(){
        closed=true;
        worker.interrupt();
        for(var socket:sockets)try{socket.close();}catch(IOException ignored){}
        sockets.clear();
    }
}
