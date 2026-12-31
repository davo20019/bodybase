package dev.loor.brand;

import java.io.*;
import java.net.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Carry the existing pinned TLS byte stream unchanged, including ALPN and receipts.
 * Separate channels let short requests run during a recording or workout. */
public final class WatchPipe implements Closeable {
    public static final UUID STREAM=UUID.fromString("4852c10a-d4ca-4324-9779-9541bf50b0be");
    public static final UUID REQUEST=UUID.fromString("150ec981-d7e3-4c21-9e90-3d1377a5d2d0");
    private final Closeable radio;
    private final Socket local;
    private final AtomicBoolean closed=new AtomicBoolean();

    private WatchPipe(Closeable radio,Socket local){
        this.radio=radio;
        this.local=local;
    }
    public static WatchPipe bridge(Closeable radio,InputStream in,OutputStream out,Socket local)throws IOException{
        var pipe=new WatchPipe(radio,local);
        try{
            local.setTcpNoDelay(true);
            InputStream tx=local.getInputStream();
            OutputStream rx=local.getOutputStream();
            new Thread(()->pipe.pump(tx,out),"Watch transmit").start();
            new Thread(()->pipe.pump(in,rx),"Watch receive").start();
            return pipe;
        }catch(IOException|RuntimeException e){pipe.close();throw e;}
    }
    // Android's TLS socket needs a TCP descriptor. Only accept the socket we
    // just opened. No token or measurement travels over this pair before TLS.
    public static Socket client(Closeable radio,InputStream in,OutputStream out)throws IOException{
        var loop=InetAddress.getByName("127.0.0.1");
        var client=new Socket();
        try(var listener=new ServerSocket(0,1,loop)){
            listener.setSoTimeout(2000);
            client.connect(listener.getLocalSocketAddress(),2000);
            client.setTcpNoDelay(true);
            Socket peer=listener.accept();
            if(!peer.getRemoteSocketAddress().equals(client.getLocalSocketAddress())){
                peer.close();
                throw new IOException("Unexpected local peer");
            }
            bridge(radio,in,out,peer);
            return client;
        }catch(IOException|RuntimeException e){
            client.close();
            throw e;
        }
    }
    private void pump(InputStream from,OutputStream to){
        try{
            byte[] block=new byte[8192];
            for(int n;(n=from.read(block))!=-1;)if(n>0)to.write(block,0,n);
        }catch(IOException|RuntimeException ignored){
            // The TLS endpoint owns retry and delivery decisions.
        }finally{close();}
    }
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        try{local.close();}catch(IOException ignored){}
        try{radio.close();}catch(IOException ignored){}
    }
}
