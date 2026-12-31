package dev.loor.brand;

import java.io.*;
import java.net.*;
import java.util.Arrays;
import java.util.Random;

/** A socket pair substitutes for the two ends of a bonded Bluetooth channel. */
public final class WatchPipeChecks {
    public static void main(String[] args)throws Exception{
        assert !WatchPipe.REQUEST.equals(WatchPipe.STREAM);
        var loop=InetAddress.getByName("127.0.0.1");
        for(boolean loseLink:new boolean[]{true,false}){
            try(var radio=new ServerSocket(0,1,loop);
                var host=new ServerSocket(0,1,loop);
                var watch=new Socket(loop,radio.getLocalPort());
                var phone=radio.accept();
                var local=new Socket(loop,host.getLocalPort());
                var server=host.accept();
                var bridge=WatchPipe.bridge(phone,phone.getInputStream(),phone.getOutputStream(),local);
                var client=WatchPipe.client(watch,watch.getInputStream(),watch.getOutputStream())){
                server.setSoTimeout(3000);
                client.setSoTimeout(3000);
                byte[] payload=new byte[799999];
                new Random(17).nextBytes(payload);
                var sending=new Thread(()->{
                    try{client.getOutputStream().write(payload);}
                    catch(IOException e){throw new AssertionError(e);}
                });
                sending.start();
                assert Arrays.equals(server.getInputStream().readNBytes(payload.length),payload);
                sending.join(2000);
                assert !sending.isAlive();
                if(loseLink){
                    phone.close();
                    assert client.getInputStream().read()==-1;
                }else{
                    server.getOutputStream().write(2);
                    assert client.getInputStream().read()==2;
                    client.close();
                    assert server.getInputStream().read()==-1;
                }
            }
        }
    }
}
