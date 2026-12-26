package dev.loor.night;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.*;
import java.util.List;

/** Blood Pressure Measurement (0x2A35), independent of the Bluetooth transport. */
final class Pressure {
    final long at;
    final int systolic, diastolic;
    final Integer pulse;
    final Boolean irregular;

    private Pressure(long at, int sys, int dia, Integer pulse, Boolean irregular) {
        this.at=at; systolic=sys; diastolic=dia;
        this.pulse=pulse; this.irregular=irregular;
    }

    String json() {
        return "{\"kind\":\"pressure-v1\",\"at\":"+at+",\"systolic\":"+systolic+
            ",\"diastolic\":"+diastolic+",\"pulse\":"+pulse+",\"irregular\":"+irregular+
            ",\"source\":\"A&D UA-651BLE\"}";
    }

    // IEEE 11073 SFLOAT has a signed 12-bit mantissa and signed decimal exponent.
    private static double number(ByteBuffer b) {
        short raw=b.getShort();
        int mantissa=(raw<<20)>>20;
        if(mantissa>=2046 || mantissa<=-2046)return Double.NaN;
        return mantissa*Math.pow(10,raw>>12);
    }

    static byte[] clock(LocalDateTime t) {
        return ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putShort((short)t.getYear()).put((byte)t.getMonthValue()).put((byte)t.getDayOfMonth())
            .put((byte)t.getHour()).put((byte)t.getMinute()).put((byte)t.getSecond()).array();
    }

    /** No substitute receipt timestamp. The BLE clock contains local calendar fields only. */
    static Pressure decode(byte[] packet, ZoneId zone, long now) {
        if(packet==null || packet.length<14)return null;
        ByteBuffer b=ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        int flags=b.get()&255;
        if((flags&2)==0 || (flags&0xe0)!=0)return null;
        int expected=14+((flags&4)!=0?2:0)+((flags&8)!=0?1:0)+((flags&16)!=0?2:0);
        if(packet.length!=expected)return null;
        double factor=(flags&1)!=0?7.500616827041697:1;
        long sys=Math.round(number(b)*factor), dia=Math.round(number(b)*factor);
        b.getShort(); // MAP is independent and may be unavailable.
        if(dia<=0 || sys<=dia || sys>65535)return null;
        long at;
        try {
            LocalDateTime stamp=LocalDateTime.of(b.getShort()&65535,b.get()&255,b.get()&255,
                b.get()&255,b.get()&255,b.get()&255);
            List<ZoneOffset> offsets=zone.getRules().getValidOffsets(stamp);
            if(offsets.size()!=1)return null; // DST gap or repeated hour cannot be resolved.
            at=stamp.toInstant(offsets.get(0)).toEpochMilli();
            if(at<=0 || at>now+120000)return null;
        } catch(DateTimeException e) {return null;}
        Integer pulse=null;
        if((flags&4)!=0){
            long rate=Math.round(number(b));
            if(rate>0&&rate<=65535)pulse=(int)rate;
        }
        if((flags&8)!=0)b.get(); // optional user ID
        // Motion / cuff fit warnings do not by themselves invalidate a completed result.
        Boolean irregular=(flags&16)!=0?(b.getShort()&4)!=0:null;
        return new Pressure(at,(int)sys,(int)dia,pulse,irregular);
    }
}
