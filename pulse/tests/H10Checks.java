package dev.loor.night;

import java.io.*;
import java.nio.*;
import java.nio.file.Files;
import java.util.Arrays;

public final class H10Checks {
    private static void automaticContact() {
        var on=H10Wear.Contact.ON;
        var off=H10Wear.Contact.OFF;
        var unknown=H10Wear.Contact.UNKNOWN;
        assert H10Wear.contact(new byte[]{6,100})==on;
        assert H10Wear.contact(new byte[]{7,100,0})==on;
        assert H10Wear.contact(new byte[]{4,0})==off;
        assert H10Wear.contact(new byte[]{2,100})==unknown;
        assert H10Wear.contact(new byte[]{7,100})==unknown;
        assert H10Wear.contact(null)==unknown;
        var wear=new H10Wear();
        wear.update(off,0);
        assert !wear.worn(0)&&!wear.shouldSave(60000);
        wear.update(on,61000);
        assert !wear.worn(61000);
        wear.update(on,67000); // a stale detection cannot confirm wear
        assert !wear.worn(67000);
        wear.update(on,68000);
        assert wear.worn(68000);
        wear.savedFrame(68200);
        wear.update(off,69000);
        assert !wear.worn(69000)&&!wear.shouldSave(78999);
        wear.update(on,77000);
        wear.update(on,78000);
        assert wear.worn(78000)&&!wear.shouldSave(79000);
        wear.savedFrame(79100);
        wear.disconnected();
        assert !wear.worn(79200)&&!wear.shouldSave(109099);
        assert wear.shouldSave(109100);

        wear=new H10Wear();
        wear.update(on,0);
        wear.update(on,1000);
        assert wear.worn(6000)&&!wear.worn(6001);
        wear.savedFrame(2000);
        wear.update(off,3000);
        wear.update(off,4000);
        wear.disconnected(); // the strap powered down after reporting removal
        assert !wear.shouldSave(12999)&&wear.shouldSave(13000);
    }
    private static byte[] packet(long ns,int... values){
        var b=ByteBuffer.allocate(10+values.length*3).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte)0).putLong(ns).put((byte)0);
        for(int value:values)b.putShort((short)value).put((byte)(value>>16));
        return b.array();
    }
    public static void main(String[] args)throws Exception{
        automaticContact();
        assert PolarH10.matches("Polar H10 TEST")&&!PolarH10.matches("Polar H9");
        assert Arrays.equals(PolarH10.start(),new byte[]{2,0,0,1,-126,0,1,1,14,0});
        assert PolarH10.startStatus(new byte[]{-16,2,0,0,0})==0;
        assert PolarH10.startStatus(new byte[]{-16,2,0,6})==6;
        assert PolarH10.startStatus(new byte[]{-16,3,0,0})<0;
        int[] values={-8388608,-255,-1,0,1,127,8388607};
        byte[] bytes=packet(123456789012345L,values);
        var frame=PolarH10.decode(bytes);
        assert frame.endNs()==123456789012345L&&Arrays.equals(values,frame.microvolts());
        assert PolarH10.decode(Arrays.copyOf(bytes,bytes.length-1))==null;
        bytes[9]=(byte)128;
        assert PolarH10.decode(bytes)==null;
        bytes[9]=0;bytes[0]=2;
        assert PolarH10.decode(bytes)==null;
        assert PolarH10.decode(null)==null&&PolarH10.decode(new byte[10])==null;
        var dir=Files.createTempDirectory("ecg-check").toFile();
        File shortFile=new File(dir,"short"),night=new File(dir,"night");
        try{
            try(var r=new EcgRecording(shortFile,"Generated",7,0)){
                r.append(frame,1);
                r.append(frame,2);
                r.intervals(new int[]{512,1024},2);
                r.append(new EcgRecording.Frame(frame.endNs()+2000000000L,values),3);
                r.disconnected();
                r.append(new EcgRecording.Frame(5,values),4);
                r.append(new EcgRecording.Frame(1,values),5);
                assert r.live().gaps()==3&&r.live().samples()==28;
                assert Arrays.equals(r.live().microvolts(),values);
            }
            var strip=EcgRecording.read(shortFile,1);
            assert strip.intervals()==2&&strip.finished()&&strip.samples()==28&&strip.gaps()==3;
            assert strip.receivedMs()==3&&Arrays.equals(strip.microvolts(),values);
            try(var f=new RandomAccessFile(shortFile,"rw")){f.setLength(f.length()-3);}
            var partial=EcgRecording.read(shortFile,0);
            assert !partial.finished()&&partial.samples()==21&&partial.gaps()==2;

            Files.delete(shortFile.toPath());
            try(var r=new EcgRecording(shortFile,"Generated",0,0)){
                r.intervals(new int[]{700,900},100);
                r.disconnected();
                r.intervals(new int[]{720},1400);
            }
            var rr=EcgRecording.read(shortFile,0);
            assert rr.hz()==0&&rr.finished()&&rr.intervals()==3&&rr.samples()==0;

            int hz=130,seconds=8*3600;
            int[] block=new int[39];
            try(var r=new EcgRecording(night,"Generated",hz,0)){
                for(int first=0;first<hz*seconds;first+=block.length){
                    for(int i=0;i<block.length;i++)block[i]=(first+i)%hz-65;
                    long ms=(first+block.length)*1000L/hz;
                    r.append(PolarH10.decode(packet(ms*1000000L,block)),ms);
                }
                assert r.live().samples()==seconds*hz&&r.live().gaps()==0;
            }
            var last=EcgRecording.read(night,seconds-4);
            assert last.samples()==seconds*hz&&last.gaps()==0&&last.finished();
            assert last.microvolts().length==4*hz;
            for(int i=0;i<4*hz;i++)assert last.microvolts()[i]==i%hz-65;
            System.out.println("Synthetic ECG passed: "+last.samples()+" samples, "+night.length()+" bytes");
        }finally{
            Files.deleteIfExists(shortFile.toPath());
            Files.deleteIfExists(night.toPath());
            Files.delete(dir.toPath());
        }
    }
}
