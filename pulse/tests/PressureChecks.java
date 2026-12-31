package dev.loor.night;

import java.time.*;
import java.nio.*;
import java.util.*;

public class PressureChecks {
    private static final ZoneId EAST=ZoneId.of("America/New_York");
    private static final LocalDateTime STAMP=LocalDateTime.of(2026,8,9,10,11,12);
    private static final long AT=STAMP.atZone(EAST).toInstant().toEpochMilli();
    private static byte[] measurement(int flags,int sys,int dia,int rate,int status){
        ByteBuffer b=ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte)flags).putShort((short)sys).putShort((short)dia).putShort((short)0x7ff);
        if((flags&2)!=0)b.put(Pressure.clock(STAMP));
        if((flags&4)!=0)b.putShort((short)rate);
        if((flags&8)!=0)b.put((byte)0x7f);
        if((flags&16)!=0)b.putShort((short)status);
        return Arrays.copyOf(b.array(),b.position());
    }
    private static Pressure decode(byte[] b){
        var result=Pressure.decode(b,EAST,AT+7200000);
        check(result.skip()==null&&result.reading()!=null);
        return result.reading();
    }
    private static void skipped(byte[] b,Pressure.Skip reason){
        var result=Pressure.decode(b,EAST,AT+365L*86400000);
        check(result.reading()==null&&result.skip()==reason&&!reason.reason.isBlank());
    }
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        byte[] full=measurement(30,118,76,64,0);
        check(Arrays.equals(Pressure.clock(STAMP),new byte[]{(byte)0xea,7,8,9,10,11,12}));
        check(decode(full).json().equals("{\"kind\":\"pressure-v1\",\"at\":"+AT+
            ",\"systolic\":118,\"diastolic\":76,\"pulse\":64,\"irregular\":false,\"source\":\"A&D UA-651BLE\"}"));
        for(int flags=0;flags<8;flags++){
            Pressure result=decode(measurement(30,118,76,64,flags));
            check(result.status==flags&&result.irregular==((flags&4)!=0)&&result.receivedAt==AT+7200000);
        }
        check(decode(measurement(2,118,76,0,0)).status==null);
        Pressure kpa=decode(measurement(31,0xf09d,0xf065,0xf284,4));
        check(kpa.at==AT&&kpa.systolic==118&&kpa.diastolic==76&&kpa.pulse==64&&kpa.irregular);
        for(int flags=0;flags<32;flags+=2){
            byte[] packet=measurement(flags,118,76,64,4);
            if((flags&2)==0){skipped(packet,Pressure.Skip.NO_TIME);continue;}
            Pressure p=decode(packet);
            check((p.pulse==null)==((flags&4)==0));
            check((p.irregular==null)==((flags&16)==0));
            if(p.irregular!=null)check(p.irregular);
        }
        check(decode(measurement(2,118,76,0,0)).json().contains("\"pulse\":null,\"irregular\":null"));
        for(int invalid:new int[]{0,0x7fe,0x7ff,0x800,0x801,0x802,0xfff}){
            skipped(measurement(2,invalid,76,0,0),Pressure.Skip.SYSTOLIC);
            skipped(measurement(2,118,invalid,0,0),Pressure.Skip.DIASTOLIC);
            check(decode(measurement(6,118,76,invalid,0)).pulse==null);
        }
        skipped(measurement(2,75,76,0,0),Pressure.Skip.ORDER);
        skipped(null,Pressure.Skip.INCOMPLETE);
        for(int n=0;n<full.length;n++)skipped(Arrays.copyOf(full,n),Pressure.Skip.INCOMPLETE);
        skipped(Arrays.copyOf(full,full.length+1),Pressure.Skip.FORMAT);
        skipped(measurement(34,118,76,0,0),Pressure.Skip.FORMAT);
        check(Pressure.decode(full,EAST,AT-120000).reading()!=null);
        check(Pressure.decode(full,EAST,AT-120001).skip()==Pressure.Skip.FUTURE);
        full[9]=0;skipped(full,Pressure.Skip.INVALID_TIME);
        for(LocalDateTime bad:new LocalDateTime[]{LocalDateTime.of(2026,3,8,2,30),LocalDateTime.of(2026,11,1,1,30)}){
            System.arraycopy(Pressure.clock(bad),0,full,7,7);
            skipped(full,bad.getMonthValue()==3?Pressure.Skip.CLOCK_GAP:Pressure.Skip.CLOCK_OVERLAP);
        }
        System.out.println("Pressure decoder checks passed");
    }
}
