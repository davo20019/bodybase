package dev.loor.night;

import java.nio.*;
import java.time.*;
import java.util.*;

/** One Report Stored Records procedure. The cursor never advances on a partial response. */
final class MeterBatch {
    record Entry(int sequence,long at,int value,Glucose.Timing timing) {}
    record Result(int last,List<Entry> entries,int skipped) {}
    private final ZoneId zone;
    private final int previous;
    private int last,offset,skipped;
    private final List<Entry> valid=new ArrayList<>();
    private final Set<Integer> expected=new HashSet<>();
    private final Map<Integer,Glucose.Timing> marks=new HashMap<>();

    MeterBatch(int previous,ZoneId zone){
        if(previous< -1||previous>65535)throw new IllegalArgumentException();
        last=this.previous=previous;this.zone=zone;
    }
    byte[] request(){
        if(previous<0)return new byte[]{1,1}; // report all on first contact
        if(previous==65535)throw new IllegalStateException(); // GLS forbids rollover
        int next=previous+1;
        return new byte[]{1,3,1,(byte)next,(byte)(next>>>8)};
    }

    private static ByteBuffer bytes(byte[] value){
        return ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static int u8(ByteBuffer b){return b.get()&255;}
    private static int u16(ByteBuffer b){return b.getShort()&65535;}

    // IEEE 11073 SFLOAT. Reject reserved values, infinities and non-numeric results.
    static int convert(int raw,boolean molar){
        int mantissa=raw&4095;
        if(mantissa==0||mantissa>=0x7fe)return -1;
        int exponent=((short)raw)>>12;
        double mg=mantissa*Math.pow(10,exponent)*(molar?18018.2:100000.0);
        long rounded=Math.round(mg);
        return rounded>=10&&rounded<=600?(int)rounded:-1;
    }
    void measurement(byte[] packet){
        ByteBuffer b=bytes(packet);
        int flags=u8(b), seq=u16(b);
        if(seq<=previous)return;
        if(seq<=last)throw new IllegalArgumentException();
        int year=u16(b),month=u8(b),day=u8(b),hour=u8(b),minute=u8(b),second=u8(b);
        if((flags&1)!=0)offset=b.getShort(); // persists until changed within this procedure
        int value=-1,type=0;
        if((flags&2)!=0){
            value=convert(u16(b),(flags&4)!=0);
            type=u8(b)&15;
        }
        int faults=(flags&8)==0?0:u16(b);
        last=seq;
        // Low battery alone does not invalidate a test. Type 10 is control solution.
        if(type<1||type>=10||value<0||(faults&~1)!=0){skipped++;return;}
        try{
            LocalDateTime wall=LocalDateTime.of(year,month,day,hour,minute,second).plusMinutes(offset);
            if(zone.getRules().getValidOffsets(wall).isEmpty()){skipped++;return;}
            long at=wall.atZone(zone).toInstant().toEpochMilli();
            if(at<=0||at>253402300799999L){skipped++;return;}
            valid.add(new Entry(seq,at,value,Glucose.Timing.UNSURE));
            if((flags&16)!=0)expected.add(seq);
        }catch(DateTimeException e){skipped++;}
    }
    void context(byte[] packet){
        ByteBuffer b=bytes(packet);
        int flags=u8(b), seq=u16(b);
        if(seq<=previous)return;
        if((flags&128)!=0)b.get(); // extended flags
        if((flags&1)!=0){b.get();b.getShort();} // carbohydrate ID + amount
        int meal=(flags&2)!=0?u8(b):0;
        Glucose.Timing timing=switch(meal){
            case 1 -> Glucose.Timing.BEFORE;
            case 2 -> Glucose.Timing.AFTER;
            case 3 -> Glucose.Timing.FASTING;
            case 5 -> Glucose.Timing.BEDTIME;
            default -> Glucose.Timing.UNSURE;
        };
        if(marks.put(seq,timing)!=null)throw new IllegalArgumentException();
    }
    Result finish(byte[] response){
        if(response.length!=4||response[0]!=6||response[1]!=0||response[2]!=1||
           (response[3]!=1&&response[3]!=6)||(response[3]==6&&last!=previous)||
           !marks.keySet().containsAll(expected))throw new IllegalArgumentException();
        List<Entry> entries=new ArrayList<>();
        for(Entry e:valid)entries.add(new Entry(e.sequence,e.at,e.value,
            marks.getOrDefault(e.sequence,Glucose.Timing.UNSURE)));
        return new Result(last,entries,skipped);
    }
}
