package dev.loor.night;

import android.Manifest;
import android.bluetooth.*;
import android.content.Context;
import android.content.pm.PackageManager;
import dev.loor.brand.WatchPipe;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** One listener per RFCOMM channel, scoped to the user-enabled watch receiver.
 * The local endpoint requires exactly the same TLS and token as private Wi-Fi. */
final class WatchBluetooth implements Closeable {
    private final BluetoothAdapter adapter;
    private final int port;
    private final Set<Closeable> sockets=ConcurrentHashMap.newKeySet();
    private volatile boolean closed,stream,request;

    static boolean permitted(Context c){
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;
    }
    WatchBluetooth(Context context,int port){
        this.port=port;
        adapter=context.getSystemService(BluetoothManager.class).getAdapter();
        if(adapter!=null){
            new Thread(()->listen(WatchPipe.STREAM),"Watch recordings").start();
            new Thread(()->listen(WatchPipe.REQUEST),"Watch requests").start();
        }
    }
    boolean ready(){return stream&&request&&!closed;}
    private void track(Closeable socket)throws IOException{
        sockets.add(socket);
        if(closed){
            sockets.remove(socket);
            socket.close();
            throw new IOException();
        }
    }
    @android.annotation.SuppressLint("MissingPermission")
    private void listen(UUID uuid){
        while(!closed){
            BluetoothServerSocket server=null;
            try{
                if(!adapter.isEnabled())throw new IOException();
                server=adapter.listenUsingRfcommWithServiceRecord("BodyReadout",uuid);
                track(server);
                if(uuid.equals(WatchPipe.STREAM))stream=true;else request=true;
                while(!closed){
                    BluetoothSocket peer=server.accept();
                    track(peer);
                    try{
                        if(peer.getRemoteDevice().getBondState()!=BluetoothDevice.BOND_BONDED||sockets.size()>8)
                            throw new IOException();
                        var local=new Socket();
                        try{
                            local.connect(new InetSocketAddress("127.0.0.1",port),2000);
                            WatchPipe.bridge(()->{
                                sockets.remove(peer);
                                peer.close();
                            },peer.getInputStream(),peer.getOutputStream(),local);
                        }catch(IOException|RuntimeException e){local.close();throw e;}
                    }catch(IOException|RuntimeException e){
                        sockets.remove(peer);
                        peer.close();
                    }
                }
            }catch(IOException|RuntimeException ignored){
                // Adapter off, permission revoked or stack restarted.
            }finally{
                if(uuid.equals(WatchPipe.STREAM))stream=false;else request=false;
                if(server!=null){
                    sockets.remove(server);
                    try{server.close();}catch(IOException ignored){}
                }
            }
            if(!closed)try{Thread.sleep(5000);}catch(InterruptedException e){return;}
        }
    }
    @Override public void close(){
        closed=true;
        for(var socket:sockets)try{socket.close();}catch(IOException ignored){}
        sockets.clear();
    }
}
