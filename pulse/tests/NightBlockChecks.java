package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.GZIPInputStream;

public final class NightBlockChecks {
    private static void append(NightBlock block,StringBuilder script,StringBuilder original,
                               long stamp,int index,int accuracy,float... values){
        if(!block.append(script,stamp,index,accuracy,values))throw new AssertionError();
        original.append(stamp).append(' ').append(index).append(' ').append(accuracy);
        SensorRows.append(original,values);
        Arrays.fill(values,0); // SensorEvent arrays can be reused immediately.
    }
    public static void main(String[] args)throws Exception{
        if(!NightBlockChecks.class.desiredAssertionStatus())throw new AssertionError("Use -ea");
        var dir=Files.createTempDirectory("night-block");
        File file=dir.resolve("test.brn").toFile();
        try{
            var block=new NightBlock();
            String header="{\"format\":1,\"session\":\""+UUID.randomUUID()+
                "\",\"mode\":\"night\",\"epoch_ms\":1800000000000,\"sensors\":[{},{}],\"part\":0,\"final\":true}";
            StringBuilder script=new StringBuilder(),original=new StringBuilder(header).append('\n');
            Random rand=new Random(57);
            for(int i=0;i<1500;i++){
                float v=Float.intBitsToFloat(rand.nextInt());
                if(!Float.isFinite(v))v=Float.NaN;
                append(block,script,original,40000000L*i-500,0,i%4-1,
                    -0f,Float.MIN_VALUE,v,Float.intBitsToFloat(rand.nextInt(1<<22)),
                    Float.NEGATIVE_INFINITY,Float.MAX_VALUE,Float.NaN);
                if(i%3==0)append(block,script,original,500000L-i,1,3,i);
                if(i%25==0){
                    String state=i+" -1 0 1 "+i+"\n";
                    original.append(state);script.append(state);
                }
            }
            assert !block.append(script,0,1,0,new float[2]); // falls back to the original row
            String end="70000000000 -2 0 1\n";
            original.append(end);script.append(end);
            try(var out=new FileOutputStream(file)){block.write(out,header,script);}
            var bytes=original.toString().getBytes(StandardCharsets.UTF_8);
            assert Arrays.equals(bytes,NightBlock.expand(file));
            assert NightBlock.queued(file);
            assert !NightBlock.queued(dir.resolve("open").toFile());
            for(boolean compact:new boolean[]{true,false}){
                UploadWindow window=new UploadWindow();
                assert window.load(dir.toFile());
                var stream=new ByteArrayOutputStream();
                window.sendReady(stream,()->false,compact);
                var in=new ByteArrayInputStream(stream.toByteArray());
                StringBuilder line=new StringBuilder();
                for(int c;(c=in.read())!='\n';){assert c>=0;line.append((char)c);}
                assert line.toString().equals((compact?"P ":"B ")+in.available());
                if(compact)assert Arrays.equals(in.readAllBytes(),Files.readAllBytes(file.toPath()));
                else assert Arrays.equals(new GZIPInputStream(in).readAllBytes(),bytes);
                assert window.acknowledge().equals(file) && window.empty();
            }
            if(args.length==1){
                Files.write(new File(args[0],"wire.brn").toPath(),Files.readAllBytes(file.toPath()));
                Files.write(new File(args[0],"original.txt").toPath(),bytes);
            }
            try(var out=new RandomAccessFile(file,"rw")){out.setLength(out.length()/2);}
            try{NightBlock.expand(file);throw new AssertionError("Truncation accepted");}
            catch(IOException expected){}
        }finally{Files.deleteIfExists(file.toPath());Files.delete(dir);}
        System.out.println("Compact and legacy night frames, event order, float bits and truncation passed");
    }
}
