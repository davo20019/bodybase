package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

public class WifiChecks {
    static void schedule(){
        NightRetry retry=new NightRetry();
        long start=123456,deadline=start+120000;
        retry.begin(start);
        int requested=0,attempts=1;
        boolean open=true;
        for(long t=start;t<deadline;t+=1000){
            if(!open && retry.resume(t,deadline)){open=true;attempts++;}
            if(open && retry.shouldPause(t,false)){retry.pause(t,deadline);open=false;}
            if(open)requested++;
        }
        assert requested==51 && attempts==3 && !retry.pending();
        System.out.println("Offline test: "+requested+" seconds requested in 120 seconds, "+attempts+" attempts");
        retry.begin(start);
        assert !retry.shouldPause(start+50000,true);
        retry.failed();
        assert !retry.shouldPause(start+50000,true);
        retry.progress(start+50000);
        retry.failed();
        assert !retry.shouldPause(start+51000,true);
        retry.failed();
        assert retry.shouldPause(start+52000,true);
        retry.pause(start+52000,deadline);
        assert !retry.resume(start+98000,deadline);
        assert retry.resume(start+99000,deadline);
        assert !retry.shouldPause(start+119999,true);
        retry.failed(); retry.failed(); retry.pause(start+110000,deadline);
        assert !retry.pending();
        retry.begin(start);
        retry.pause(start+15000,deadline);
        assert retry.pending();
        retry.cancel();
        assert !retry.resume(start+40000,deadline);
        retry.begin(start);
        retry.pause(start+15000,deadline);
        assert !retry.resume(deadline,deadline) && !retry.pending();
    }
    static void stalledReceiver(){
        NightRetry retry=new NightRetry();
        long start=5000,end=start+120000;
        retry.begin(start);
        // Wi-Fi is still connected. A blocked write or repeated handshakes
        // without any file receipts must not keep the request alive.
        for(long t=start;t<start+25000;t+=1000)assert !retry.shouldPause(t,true);
        assert retry.shouldPause(start+25000,true);
        retry.pause(start+25000,end);
        assert !retry.resume(start+39000,end);
        assert retry.resume(start+40000,end);
        assert !retry.shouldPause(start+40000,true);
        // A slow but productive transfer can outlive several timeout periods.
        for(long t=start+60000;t<end;t+=20000){
            assert !retry.shouldPause(t,true);
            retry.progress(t);
        }
        assert !retry.shouldPause(end-1,true);
        // The next checkpoint has its own join and receipt deadlines.
        start=end+1800000;
        retry.begin(start);
        assert !retry.shouldPause(start+14000,false);
        assert !retry.shouldPause(start+15000,true);
        retry.progress(start+34000);
        assert !retry.shouldPause(start+58999,true);
        assert retry.shouldPause(start+59000,true);
        retry.pause(start+59000,start+120000);
        assert retry.resume(start+99000,start+120000);
        assert !retry.shouldPause(start+99000,true);
    }
    static class SocketSink extends ByteArrayOutputStream {
        int writes;
        @Override public void write(byte[] b,int off,int len){
            writes++;
            super.write(b,off,len);
        }
    }
    static void upload(File dir)throws IOException{
        UploadWindow batch=new UploadWindow();
        ByteArrayOutputStream expected=new ByteArrayOutputStream();
        int[] sizes={35926,48402,131,36000,44502,82942};
        Random random=new Random(8);
        for(int i=0;i<sizes.length;i++){
            byte[] body=new byte[sizes[i]];
            random.nextBytes(body);
            File f=new File(dir,i+(i==2?".spot":".gz"));
            Files.write(f.toPath(),body);
            expected.write(((i==2?"O ":"B ")+body.length+"\n").getBytes(StandardCharsets.US_ASCII));
            expected.write(body);
        }
        assert batch.load(dir);
        try{
            batch.sendReady(new OutputStream(){
                public void write(int b)throws IOException{throw new IOException("offline");}
            },()->false);
            throw new AssertionError("missing disconnect");
        }catch(IOException offline){assert "offline".equals(offline.getMessage());}
        assert dir.list().length==6;
        batch.reset();
        assert batch.load(dir);
        SocketSink socket=new SocketSink();
        batch.sendReady(socket,()->false);
        assert Arrays.equals(expected.toByteArray(),socket.toByteArray());
        assert socket.writes<12;
        System.out.println("Recovered 6 unconfirmed files with identical framing. Stream writes: 12 -> "+socket.writes);
        assert !batch.empty() && !batch.more();
        for(int i=0;i<sizes.length;i++){
            File file=batch.acknowledge();
            assert file.getName().startsWith(i+".");
            Files.delete(file.toPath());
        }
        assert batch.empty();
    }
    public static void main(String[] args)throws Exception{
        if(!WifiChecks.class.desiredAssertionStatus())throw new IllegalStateException("Run with -ea");
        schedule();
        stalledReceiver();
        File dir=Files.createTempDirectory("pulse-wifi").toFile();
        try{upload(dir);}
        finally{
            for(File f:dir.listFiles())Files.delete(f.toPath());
            Files.delete(dir.toPath());
        }
    }
}
