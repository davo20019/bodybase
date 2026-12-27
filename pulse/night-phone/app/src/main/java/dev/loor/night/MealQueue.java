package dev.loor.night;

import android.content.Context;
import android.util.Base64;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import org.json.*;

final class MealQueue {
    private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"meals");}
    static File[] pending(Context c){
        File[] files=dir(c).listFiles((d,n)->n.endsWith(".json"));
        return files==null?new File[0]:files;
    }
    static boolean contains(Context c,String id){return new File(dir(c),id+".json").exists();}
    static boolean owns(Context c, File f){return dir(c).equals(f.getParentFile());}

    static void enqueue(Context c,String id,long at,String note,List<byte[]> jpegs)throws Exception{
        File parent=dir(c);
        if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException();
        JSONArray photos=new JSONArray();
        for(byte[] jpeg:jpegs)photos.put(Base64.encodeToString(jpeg,Base64.NO_WRAP));
        String msg=new JSONObject().put("kind","meal-v2").put("id",id)
            .put("at",at).put("note",note).put("jpegs",photos).toString();
        File tmp=File.createTempFile("upload-",".tmp",parent);
        try{
            try(FileOutputStream stream=new FileOutputStream(tmp)){
                stream.write(msg.getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
            Files.move(tmp.toPath(),new File(parent,id+".json").toPath(),StandardCopyOption.ATOMIC_MOVE);
        }finally{tmp.delete();}
        PressureSync.retry(c);
    }
    static void acknowledge(Context c,File f)throws IOException{
        String key=f.getName().replace(".json","");
        long now=System.currentTimeMillis();
        var prefs=c.getSharedPreferences("meals",0);
        var edit=prefs.edit().putLong(key,now).putLong("last",now);
        for(String old:prefs.getAll().keySet())
            if(!old.equals("last")&&!old.equals(key)&&now-prefs.getLong(old,0)>7*86400000L)edit.remove(old);
        if(!edit.commit())
            throw new IOException();
        Files.delete(f.toPath());
    }
}
