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
    private static Pressure decode(byte[] b){return Pressure.decode(b,EAST,AT+7200000);}
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        byte[] full=measurement(30,118,76,64,0);
        check(Arrays.equals(Pressure.clock(STAMP),new byte[]{(byte)0xea,7,8,9,10,11,12}));
        check(decode(full).json().equals("{\"kind\":\"pressure-v1\",\"at\":"+AT+
            ",\"systolic\":118,\"diastolic\":76,\"pulse\":64,\"irregular\":false,\"source\":\"A&D UA-651BLE\"}"));
        Pressure kpa=decode(measurement(31,0xf09d,0xf065,0xf284,4));
        check(kpa.at==AT&&kpa.systolic==118&&kpa.diastolic==76&&kpa.pulse==64&&kpa.irregular);
        for(int flags=0;flags<32;flags+=2){
            Pressure p=decode(measurement(flags,118,76,64,4));
            if((flags&2)==0){check(p==null);continue;}
            check((p.pulse==null)==((flags&4)==0));
            check((p.irregular==null)==((flags&16)==0));
            if(p.irregular!=null)check(p.irregular);
        }
        check(decode(measurement(2,118,76,0,0)).json().contains("\"pulse\":null,\"irregular\":null"));
        for(int invalid:new int[]{0,0x7fe,0x7ff,0x800,0x801,0x802,0xfff}){
            check(decode(measurement(2,invalid,76,0,0))==null);
            check(decode(measurement(2,118,invalid,0,0))==null);
            check(decode(measurement(6,118,76,invalid,0)).pulse==null);
        }
        check(decode(measurement(2,75,76,0,0))==null);
        for(int n=0;n<full.length;n++)check(decode(Arrays.copyOf(full,n))==null);
        check(decode(Arrays.copyOf(full,full.length+1))==null);
        check(Pressure.decode(full,EAST,AT-3600000)==null);
        full[9]=0;check(decode(full)==null);
        for(LocalDateTime bad:new LocalDateTime[]{LocalDateTime.of(2026,3,8,2,30),LocalDateTime.of(2026,11,1,1,30)}){
            System.arraycopy(Pressure.clock(bad),0,full,7,7);
            check(Pressure.decode(full,EAST,AT+365L*86400000)==null);
        }
        System.out.println("Pressure decoder checks passed");
    }
}
