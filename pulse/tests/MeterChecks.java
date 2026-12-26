package dev.loor.night;
import java.nio.*;
import java.time.*;
import java.util.*;

public final class MeterChecks {
    static byte[] packet(int flags,int seq,int offset,int raw,int type,int fault){
        ByteBuffer b=ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte)flags).putShort((short)seq).putShort((short)2026).put(new byte[]{12,23,0,10,20});
        if((flags&1)!=0)b.putShort((short)offset);
        if((flags&2)!=0)b.putShort((short)raw).put((byte)type);
        if((flags&8)!=0)b.putShort((short)fault);
        return Arrays.copyOf(b.array(),b.position());
    }
    static void expect(boolean b){if(!b)throw new AssertionError();}
    static final byte[] OK={6,0,1,1},EMPTY={6,0,1,6};
    static void bad(Runnable action){
        try{action.run();throw new AssertionError();}catch(RuntimeException expected){}
    }
    public static void main(String[] args){
        ZoneId zone=ZoneId.of("America/New_York");
        MeterBatch a=new MeterBatch(-1,zone);
        expect(Arrays.equals(a.request(),new byte[]{1,1}));
        a.measurement(packet(19,0,-40,0xb06a,0x11,0));
        bad(()->a.finish(OK));
        a.context(new byte[]{(byte)131,0,0,0,1,0,0,2});
        a.measurement(packet(6,1,0,0xc03b,0x12,0));
        a.measurement(packet(3,2,10,0xb06a,0x1a,0));
        a.measurement(packet(10,3,0,0xb06a,0x11,4));
        a.measurement(packet(10,4,0,0xb06a,0x11,1));
        a.measurement(packet(2,5,0,0x07ff,0x11,0));
        a.measurement(packet(0,6,0,0,0,0));
        var r=a.finish(OK);
        expect(r.last()==6&&r.entries().size()==3&&r.skipped()==4);
        var e=r.entries().get(0);
        expect(e.value()==106&&e.timing()==Glucose.Timing.AFTER);
        expect(e.at()==Instant.parse("2026-12-23T04:30:20Z").toEpochMilli());
        expect(r.entries().get(1).value()==106&&r.entries().get(1).at()==e.at());
        expect(r.entries().get(2).at()==e.at()+50*60000);
        bad(()->a.finish(EMPTY));bad(()->a.finish(new byte[]{6,0,1,8}));
        bad(()->a.finish(new byte[]{6,0,2,1}));
        var b=new MeterBatch(0x01ff,zone);
        expect(Arrays.equals(b.request(),new byte[]{1,3,1,0,2}));
        b.measurement(packet(3,30,1,0xb06a,0x11,0));
        expect(b.finish(EMPTY).last()==511&&b.finish(EMPTY).entries().isEmpty());
        bad(()->b.measurement(new byte[]{3,1,3}));
        bad(()->new MeterBatch(65535,zone).request());
        Glucose.Timing[] marks={Glucose.Timing.UNSURE,Glucose.Timing.BEFORE,Glucose.Timing.AFTER,Glucose.Timing.FASTING,Glucose.Timing.UNSURE,Glucose.Timing.BEDTIME};
        for(int i=0;i<marks.length;i++){
            MeterBatch c=new MeterBatch(-1,zone);
            c.measurement(packet(19,65432,5,0xb06a,0x11,0));
            c.context(new byte[]{2,(byte)152,(byte)255,(byte)i});
            expect(c.finish(OK).entries().get(0).timing()==marks[i]);
        }
        System.out.println("Meter protocol checks passed");
    }
}
