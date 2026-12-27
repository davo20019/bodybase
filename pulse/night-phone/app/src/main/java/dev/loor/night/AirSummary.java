package dev.loor.night;

import com.google.gson.*;
import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;

import static dev.loor.night.Air11.check;

/** Only the daily Summary spool. Never request other historical datasets. */
final class AirSummary {
    private static final int ROUND=32768, FRAGMENT=2600;
    private static final long DAY=86400000L;
    private static final DateTimeFormatter ISO=new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private final long now;
    private final ByteArrayOutputStream payload=new ByteArrayOutputStream();
    private final SortedMap<Long,JsonObject> days=new TreeMap<>();
    private long from;
    private int rounds,seq,spool=-1;
    private boolean pulling,finished;
    AirSummary(long now){this.now=now;from=now-3*DAY;}

    JsonObject start(){
        check(!finished&&rounds++<4);
        seq=0;spool=-1;pulling=false;payload.reset();
        JsonObject point=new JsonObject(),address=new JsonObject(),params=new JsonObject();
        point.addProperty("fromDateTime",ISO.format(Instant.ofEpochMilli(from)));
        address.add("Summary",point);
        params.add("spoolAddress",address);params.addProperty("maxSpoolSize",ROUND);
        return params;
    }
    JsonObject response(JsonObject result){
        int id=result.get("spoolId").getAsInt();
        check(!finished&&id>=0&&!pulling);
        if(spool!=-1){check(id==spool);pulling=true;return null;}
        spool=id;
        JsonObject params=new JsonObject();
        params.addProperty("spoolId",spool);
        params.addProperty("maxFragmentSize",FRAGMENT);
        params.addProperty("maxNotifications",0);
        return params;
    }

    // Returns true only after the last independently verified round.
    boolean fragment(JsonObject p)throws Exception{
        check(!finished&&pulling&&p.get("spoolId").getAsInt()==spool);
        String status=p.get("status").getAsString();
        String data=p.has("data")&&!p.get("data").isJsonNull()?p.get("data").getAsString():"";
        if(!data.isEmpty()){
            check(p.get("seq").getAsInt()==seq++);
            byte[] bytes=Base64.getDecoder().decode(data);
            check(bytes.length>0&&bytes.length<=FRAGMENT&&payload.size()+bytes.length<=ROUND);
            payload.write(bytes);
        }
        if(status.equals("SPOOL_INCOMPLETE")){check(!data.isEmpty());return false;}
        boolean more=status.equals("SPOOL_COMPLETE_MORE_DATA_PENDING");
        check(more||status.equals("SPOOL_COMPLETE_NO_MORE_DATA"));
        byte[] bytes=payload.toByteArray();
        if(bytes.length>0||p.has("spoolHash")){
            String encoded=p.get("spoolHash").getAsString();
            byte[] expected=encoded.matches("[a-fA-F0-9]{64}")?Air11.decode(encoded):Base64.getDecoder().decode(encoded);
            check(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),expected));
        }
        parse(bytes);
        if(more){
            String next=p.getAsJsonObject("nextSpoolAddress").getAsJsonObject("Summary").get("fromDateTime").getAsString();
            long ms=Instant.parse(next).toEpochMilli();
            check(ms>from&&ms<=now+DAY);from=ms;
        }
        finished=!more;pulling=false;return true;
    }
    boolean done(){return finished;}
    JsonArray records(){
        check(finished);
        JsonArray result=new JsonArray();days.values().forEach(result::add);return result;
    }

    // The wire format is protobuf. Read only known numeric fields and skip
    // unknown extensions by wire type. A missing measurement is never zero.
    private static final class Fields {
        final ByteBuffer in;
        int tag,wire;
        Fields(ByteBuffer b){in=b.order(ByteOrder.LITTLE_ENDIAN);}
        long varint(){
            long v=0;
            for(int shift=0;shift<64;shift+=7){
                int x=in.get()&255;
                check(shift<63||x<2);
                v|=(long)(x&127)<<shift;
                if(x<128)return v;
            }
            throw new IllegalArgumentException();
        }
        boolean next(){
            if(!in.hasRemaining())return false;
            long key=varint();check(key>=8&&key<=0xffffffffL);
            tag=(int)(key>>>3);wire=(int)key&7;
            return true;
        }
        long number(){
            if(wire==1)return in.getLong();
            if(wire==5)return Integer.toUnsignedLong(in.getInt());
            check(wire==0);return varint();
        }
        Fields child(){
            check(wire==2);
            long n=varint();check(n>=0&&n<=in.remaining());
            ByteBuffer b=in.slice();b.limit((int)n);in.position(in.position()+(int)n);
            return new Fields(b);
        }
        void skip(){if(wire==2)child();else number();}
    }
    private static void put(JsonObject row,String key,long value,long max){
        if(value<0||value>max)return; // e.g. device unavailable sentinel
        check(!row.has(key));row.addProperty(key,value);
    }
    private void parse(byte[] bytes){
        Fields root=new Fields(ByteBuffer.wrap(bytes));
        while(root.next()){
            if(root.tag!=2){root.skip();continue;}
            Fields f=root.child();
            JsonObject row=new JsonObject();
            long marker=0,start=0,end=0;
            while(f.next()){
                switch(f.tag){
                    case 1 -> marker=f.number();
                    case 2 -> start=f.number();
                    case 3 -> end=f.number();
                    case 4 -> {long n=f.number();row.addProperty("offset_min",(n>>>1)^-(n&1));}
                    case 5 -> put(row,"minutes",f.number(),1500);
                    case 7 -> put(row,"ahi_x100",f.number(),36000);
                    case 14 -> {
                        Fields leak=f.child();
                        while(leak.next()){
                            if(leak.tag==2||leak.tag==4)
                                put(row,leak.tag==2?"leak50_cls":"leak95_cls",leak.number(),1000);
                            else leak.skip();
                        }
                    }
                    default -> f.skip();
                }
            }
            if(marker!=1||!row.has("minutes")||row.get("minutes").getAsInt()==0)continue;
            check(end-start==DAY&&start>=now-4*DAY&&start<=now+3600000L);
            if(row.has("offset_min"))check(Math.abs(row.get("offset_min").getAsDouble())<=840);
            row.addProperty("start",start);row.addProperty("end",end);
            days.put(start,row);check(days.size()<=5);
        }
    }
}
