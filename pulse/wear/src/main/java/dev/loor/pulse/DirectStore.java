package dev.loor.pulse;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.json.*;

final class DirectStore {
    static File write(Context c,String name,byte[] bytes)throws IOException{
        File root=c.getDir("outbox",Context.MODE_PRIVATE);
        if(root.getUsableSpace()<100*1024*1024L || bytes.length>799999)throw new IOException();
        File dest=new File(root,name),temp=File.createTempFile("direct",".tmp",root);
        try{
            try(FileOutputStream out=new FileOutputStream(temp)){
                out.write(bytes);out.getFD().sync();
            }
            Files.move(temp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE);
            if(Look.toPhone(c))try{RecoveryJob.schedule(c);}catch(RuntimeException ignored){}
            return dest;
        }finally{temp.delete();}
    }
    static File spot(Context c,long time,int percent)throws Exception{
        JSONObject body=new JSONObject().put("status","complete").put("at",time).put("pct",percent);
        return write(c,time+"_"+UUID.randomUUID()+".spot",body.toString().getBytes(StandardCharsets.UTF_8));
    }
    // Independent, user-started lab recording, preserving vendor status fields.
    static File lab(Context c,long time,JSONArray sensors,String text,String link)throws Exception{
        return lab(c,time,sensors,text,link,null);
    }
    static File lab(Context c,long time,JSONArray sensors,String text,String link,JSONObject timing)throws Exception{
        // The phone reserved this random session ID for exactly one cuff reading.
        String id=link==null?UUID.randomUUID().toString():
            new UUID(Long.parseUnsignedLong(link.substring(0,16),16),
                Long.parseUnsignedLong(link.substring(16),16)).toString();
        JSONObject meta=new JSONObject().put("format",1).put("session",id).put("epoch_ms",time)
            .put("part",0).put("final",true).put("mode","research").put("sensors",sensors);
        if(timing!=null)meta.put("cuffCapture",timing);
        if(text.length()>950000)throw new IOException();
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(GZIPOutputStream out=new GZIPOutputStream(buf)){
            out.write((meta+"\n"+text).getBytes(StandardCharsets.US_ASCII));
        }
        return write(c,time+"_"+id+"_0000000.gz",buf.toByteArray());
    }
}
