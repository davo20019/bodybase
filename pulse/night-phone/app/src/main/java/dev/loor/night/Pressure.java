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
    final Integer status;
    final long receivedAt;

    private Pressure(long at, int sys, int dia, Integer pulse, Integer status, long receivedAt) {
        this.at=at; systolic=sys; diastolic=dia;
        this.pulse=pulse; this.status=status; this.receivedAt=receivedAt;
        this.irregular=status==null?null:(status&4)!=0;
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

    enum Skip {
        INCOMPLETE("The cuff sent an incomplete reading."),
        FORMAT("The cuff sent a data format this app can’t read."),
        NO_TIME("The cuff didn’t include a measurement time. Check that its clock is set."),
        INVALID_TIME("The cuff sent an invalid date or time. Check that its clock is set."),
        CLOCK_GAP("The reading’s time falls in the hour skipped when the clocks moved forward."),
        CLOCK_OVERLAP("The reading’s time occurred twice when the clocks moved back."),
        FUTURE("The reading is more than two minutes ahead of your phone. Check the cuff’s clock."),
        SYSTOLIC("The cuff didn’t send a valid top number (SYS)."),
        DIASTOLIC("The cuff didn’t send a valid bottom number (DIA)."),
        ORDER("The top number (SYS) was no higher than the bottom number (DIA).");

        final String reason;
        Skip(String reason){this.reason=reason;}
    }
    record Result(Pressure reading, Skip skip) {}
    private static Result skipped(Skip reason){return new Result(null,reason);}

    /** No substitute receipt timestamp. The BLE clock contains local calendar fields only. */
    static Result decode(byte[] packet, ZoneId zone, long now) {
        if(packet==null || packet.length<7)return skipped(Skip.INCOMPLETE);
        ByteBuffer b=ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        int flags=b.get()&255;
        if((flags&0xe0)!=0)return skipped(Skip.FORMAT);
        if((flags&2)==0)return skipped(Skip.NO_TIME);
        int expected=14+((flags&4)!=0?2:0)+((flags&8)!=0?1:0)+((flags&16)!=0?2:0);
        if(packet.length<expected)return skipped(Skip.INCOMPLETE);
        if(packet.length>expected)return skipped(Skip.FORMAT);
        double factor=(flags&1)!=0?7.500616827041697:1;
        long sys=Math.round(number(b)*factor), dia=Math.round(number(b)*factor);
        b.getShort(); // MAP is independent and may be unavailable.
        if(sys<=0 || sys>65535)return skipped(Skip.SYSTOLIC);
        if(dia<=0 || dia>65535)return skipped(Skip.DIASTOLIC);
        if(sys<=dia)return skipped(Skip.ORDER);
        long at;
        try {
            LocalDateTime stamp=LocalDateTime.of(b.getShort()&65535,b.get()&255,b.get()&255,
                b.get()&255,b.get()&255,b.get()&255);
            List<ZoneOffset> offsets=zone.getRules().getValidOffsets(stamp);
            if(offsets.isEmpty())return skipped(Skip.CLOCK_GAP);
            if(offsets.size()>1)return skipped(Skip.CLOCK_OVERLAP);
            at=stamp.toInstant(offsets.get(0)).toEpochMilli();
            if(at<=0)return skipped(Skip.INVALID_TIME);
            if(at>now+120000)return skipped(Skip.FUTURE);
        } catch(DateTimeException e) {return skipped(Skip.INVALID_TIME);}
        Integer pulse=null;
        if((flags&4)!=0){
            long rate=Math.round(number(b));
            if(rate>0&&rate<=65535)pulse=(int)rate;
        }
        if((flags&8)!=0)b.get(); // optional user ID
        // Motion / cuff fit warnings do not by themselves invalidate a completed result.
        Integer status=(flags&16)!=0?b.getShort()&65535:null;
        return new Result(new Pressure(at,(int)sys,(int)dia,pulse,status,now),null);
    }
}
