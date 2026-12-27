package dev.loor.night;
import com.google.gson.*;
import java.io.*;
import java.util.*;
import java.security.MessageDigest;
import static dev.loor.night.Air11.check;
public class AirSummaryChecks {
    static void number(ByteArrayOutputStream b,long n){
        while(n>=128){b.write((int)n|128);n>>>=7;}b.write((int)n);
    }
    static byte[] fixture(long now){
        var b=new ByteArrayOutputStream();
        long start=now-36000000;
        number(b,8);number(b,1);number(b,16);number(b,start);number(b,24);number(b,start+86400000);
        number(b,32);number(b,599);number(b,40);number(b,375);number(b,56);number(b,245);
        number(b,114);number(b,4);number(b,16);number(b,0);number(b,32);number(b,12);
        var root=new ByteArrayOutputStream();
        number(root,18);number(root,b.size());root.writeBytes(b.toByteArray());return root.toByteArray();
    }
    static JsonObject packet(byte[] bytes,int seq,boolean done)throws Exception{
        var p=new JsonObject();p.addProperty("spoolId",12);p.addProperty("seq",seq);
        p.addProperty("data",Base64.getEncoder().encodeToString(bytes));
        p.addProperty("status",done?"SPOOL_COMPLETE_NO_MORE_DATA":"SPOOL_INCOMPLETE");
        if(done)p.addProperty("spoolHash",Air11.hex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        return p;
    }
    static AirSummary start(long now){
        var s=new AirSummary(now);s.start();
        var id=new JsonObject();id.addProperty("spoolId",12);
        s.response(id);s.response(id);
        return s;
    }
    public static void main(String[] args)throws Exception{
        long now=1780000000000L;
        byte[] bytes=fixture(now);
        var s=start(now);
        check(!s.fragment(packet(Arrays.copyOf(bytes,6),0,false)));
        var p=packet(bytes,1,true);
        p.addProperty("data",Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes,6,bytes.length)));
        check(s.fragment(p)&&s.done());
        var row=s.records().get(0).getAsJsonObject();
        check(row.get("minutes").getAsInt()==375&&row.get("offset_min").getAsInt()==-300);
        check(row.get("leak50_cls").getAsInt()==0&&row.get("leak95_cls").getAsInt()==12);
        for(String key:List.of("seq","spoolHash","spoolId")){
            var bad=packet(bytes,0,true);bad.addProperty(key,888);
            try{start(now).fragment(bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
        }
        var empty=start(now);
        check(empty.fragment(packet(new byte[0],0,true))&&empty.records().size()==0);
        var multi=start(now);var first=packet(bytes,0,true);
        first.addProperty("status","SPOOL_COMPLETE_MORE_DATA_PENDING");
        var next=new JsonObject();var point=new JsonObject();
        point.addProperty("fromDateTime",java.time.Instant.ofEpochMilli(now-1000).toString());
        next.add("Summary",point);first.add("nextSpoolAddress",next);
        check(multi.fragment(first)&&!multi.done());multi.start();
        var id=new JsonObject();id.addProperty("spoolId",12);
        multi.response(id);multi.response(id);
        check(multi.fragment(packet(new byte[0],0,true))&&multi.records().size()==1);
        System.out.println("Air11 daily summary, fragmented responses, continuation, integrity and empty response passed");
    }
}
