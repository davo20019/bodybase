package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

public final class PowerChecks {
    private static void power(){
        SessionPower p=new SessionPower();
        int reads=0;
        for(long t=0;t<8*3600000L;t+=1000){
            p.batteryChanged(80,100,0,3);
            if(p.due(t)){p.update(t,80,false);reads++;}
            assert !p.low() && !p.charging();
        }
        assert reads==960;
        long now=8*3600000L-1000;
        p.batteryChanged(80,100,1,2);
        assert p.due(now);
        p.update(now,80,true);
        assert p.charging() && !p.due(now+1);
        p.invalidate();
        assert p.due(now+1);
        p.update(now,19,false);
        p.batteryChanged(15,100,0,3);
        assert p.due(now+2);
        for(int level:new int[]{Integer.MIN_VALUE,-1,0,15,16,17}){
            p.update(now,level,false);
            assert p.due(now+1);
            assert p.low()==(level==0 || level==15);
        }
        assert BreathClock.keepDisplay(true,9999);
        assert !BreathClock.keepDisplay(true,10000);
        assert !BreathClock.keepDisplay(true,129999);
        assert BreathClock.keepDisplay(false,129999);
        System.out.println("Stable 8h guard reads: "+reads+" vs 28800. Power events, cutoff and display checks passed");
    }
    private static void transfers(File dir)throws Exception{
        UploadWindow w=new UploadWindow();
        File tmp=new File(dir,"temp.tmp");
        Files.createFile(tmp.toPath());
        for(int i=31;i>0;i--)Files.createFile(new File(dir,String.format(Locale.ROOT,"%03d.gz",i)).toPath());
        assert w.load(dir);
        File first=w.next();
        assert first.getName().equals("001.gz");
        for(int i=0;i<5;i++)assert w.next()!=null;
        assert w.next()==null && w.more();
        assert w.acknowledge().equals(first);
        Files.delete(first.toPath());
        w.reset(); // disconnect with five in flight
        assert w.acknowledge()==null;
        assert w.load(dir);
        File late=new File(dir,"032.spot");
        Files.createFile(late.toPath());
        for(int i=2;i<=31;i++){
            assert w.load(dir);
            while(w.next()!=null){}
            File f=w.acknowledge();
            assert f.getName().equals(String.format(Locale.ROOT,"%03d.gz",i));
            Files.delete(f.toPath());
        }
        assert w.empty() && late.exists();
        assert w.load(dir) && w.next().equals(late) && !w.empty();
        assert w.acknowledge().equals(late);
        Files.delete(late.toPath());
        assert w.load(dir) && w.empty() && tmp.exists();
        assert !w.load(tmp);
        System.out.println("Six-part window, disconnect, ordered retry and final write race passed");
    }
    private static final class CountWrites extends FileOutputStream {
        int count;
        CountWrites(File f)throws IOException{super(f);}
        @Override public void write(byte[] b,int offset,int length)throws IOException{
            count++;
            super.write(b,offset,length);
        }
    }
    private static void recording(File dir)throws Exception{
        String header="{\"unit\":\"°C · µs\"}";
        StringBuilder rows=new StringBuilder();
        Random r=new Random(7);
        while(rows.length()<400000)rows.append(r.nextInt()).append(" 2 1 ").append(r.nextFloat()).append(" NaN\n");
        byte[] expected=(header+"\n"+rows).getBytes(StandardCharsets.UTF_8);
        File file=new File(dir,"part.tmp");
        CountWrites old=new CountWrites(file);
        try(GZIPOutputStream gzip=new GZIPOutputStream(old)){gzip.write(expected);}
        long priorSize=file.length();
        CountWrites out=new CountWrites(file);
        PartWriter.write(out,header,rows);
        try(GZIPInputStream in=new GZIPInputStream(new FileInputStream(file))){
            assert Arrays.equals(in.readAllBytes(),expected);
        }
        assert file.length()==priorSize && out.count<old.count;
        System.out.println("Part content identical, same compressed size. Bulk writes: "+old.count+" -> "+out.count);
    }
    public static void main(String[] args)throws Exception{
        if(!PowerChecks.class.desiredAssertionStatus())throw new IllegalStateException("Use -ea");
        power();
        File dir=Files.createTempDirectory("pulse-power-test").toFile();
        try{transfers(dir); recording(dir);}
        finally{
            for(File f:Objects.requireNonNull(dir.listFiles()))Files.delete(f.toPath());
            Files.delete(dir.toPath());
        }
    }
}
