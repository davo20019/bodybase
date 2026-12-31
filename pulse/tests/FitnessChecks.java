package dev.loor.night;

import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** Construct all notifications here. No physical devices, recorded workouts or addresses. */
public class FitnessChecks {
    static ByteBuffer packet(int n){return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);}
    public static void main(String[] args)throws Exception{
        long t=1_750_000_000_000L,day=86_400_000L;
        assert FitnessData.remembered(1,t,t+2*day-1);
        assert !FitnessData.remembered(1,t,t+2*day);
        assert FitnessData.remembered(1,t+day,t+2*day);
        assert !FitnessData.remembered(0,t,t);
        assert FitnessData.remembered(2,t,t+10*day);
        var bike=new FitnessData("bike");
        var power=packet(4).putShort((short)0x41).putShort((short)110).array();
        assert bike.feed(power,t)==null;
        byte[] frame=packet(6).putShort((short)4).putShort((short)1440).putShort((short)96).array();
        var s=bike.feed(frame,t+10);
        assert s.speed==1440&&s.cadence==96&&s.power==110&&s.moving("bike");
        assert bike.feed(frame,t+30).power==null;
        assert bike.feed(Arrays.copyOf(frame,4),t+30)==null;
        assert bike.feed(power,t)==null&&bike.feed(frame,t+3000).power==null;
        s.cadence=0;assert !s.moving("bike");s.cadence=96;
        for(int size:new int[]{1,2}){
            var bytes=packet(7+size).putShort((short)0x260).putShort((short)1200).put((byte)7);
            if(size==2)bytes.put((byte)0);
            var reading=bike.feed(bytes.putShort((short)80).put((byte)95).array(),t);
            assert reading.resistance==7&&reading.power==80&&reading.pulse==95;
        }
        var rower=new FitnessData("rower").feed(packet(7).putShort((short)8).put((byte)50)
            .putShort((short)200).putShort((short)125).array(),t);
        assert rower.speed==1440&&rower.rate==50&&rower.moving("rower");
        var walk=new FitnessData("treadmill").feed(packet(8).putShort((short)8).putShort((short)600)
            .putShort((short)-25).putShort((short)0).array(),t);
        assert walk.incline==-25&&walk.speed==600&&walk.moving("treadmill");
        var cross=new FitnessData("elliptical").feed(packet(9).putShort((short)0x8008).put((byte)0)
            .putShort((short)0).putShort((short)55).putShort((short)-1).array(),t);
        assert cross.rate==110&&cross.moving("elliptical");
        var dir=Files.createTempDirectory("portable");
        var journal=new GymLog(dir.toFile(),"bike");
        s.pulse=123;
        try{journal.append(t,s,"Polar H10 SIMULATED");throw new AssertionError();}
        catch(java.io.IOException expected){}
        for(int i=0;i<30;i++){
            journal.append(t+1000*i,s,i<12?"polar_h10":"watch");
            journal.append(t+1000*i+1,s,"machine");
        }
        assert GymLog.pending(dir.toFile()).length==0;
        assert journal.finish();
        var record=GymLog.pending(dir.toFile())[0].toPath();
        String text=Files.readString(record);
        assert text.contains("portable-workout-v1")&&text.contains(s.row(t))&&!text.contains(s.row(t+1));
        assert text.endsWith("\"heart_rate_sources\":[["+t+",\"polar_h10\"],["+(t+12000)+",\"watch\"]]}");
        assert !text.contains("SIMULATED");
        if(args.length==1)Files.copy(record,Path.of(args[0]));
        Files.delete(record);
        Files.writeString(dir.resolve("test.part"),text.substring(0,text.indexOf("[[")+1)+"\n"+s.row(t)+"\n[1,");
        GymLog.recover(dir.toFile());
        assert Files.readString(dir.resolve("test.json")).endsWith(s.row(t)+"]}");
        Files.delete(dir.resolve("test.json"));
        Files.writeString(dir.resolve("test.part"),text.substring(0,text.indexOf("[[")+1)+"\nwatch\t"+s.row(t)+"\nnone\t[1,");
        GymLog.recover(dir.toFile());
        assert Files.readString(dir.resolve("test.json")).endsWith("\"heart_rate_sources\":[["+t+",\"watch\"]]}");
        Files.delete(dir.resolve("test.json"));
        Files.delete(dir);
    }
}
