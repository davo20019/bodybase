package dev.loor.night;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.json.JSONObject;

/** Private outbox using the existing persistent Wi-Fi job and per-file Mac ACK. */
final class BreathSync {
    private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"checks");}
    static File file(Context c,String id){return new File(dir(c),id+".json");}
    static boolean owns(Context c,File f){return dir(c).equals(f.getParentFile());}
    static File[] pending(Context c){
        File[] entries=dir(c).listFiles((d,n)->n.endsWith(".json"));
        return entries==null?new File[0]:entries;
    }
    static void queue(Context c,String id,JSONObject doc)throws IOException{
        File folder=dir(c);
        if(!folder.isDirectory()&&!folder.mkdirs())throw new IOException();
        File temp=File.createTempFile("capture",".tmp",folder);
        try{
            try(FileOutputStream f=new FileOutputStream(temp)){
                f.write(doc.toString().getBytes(StandardCharsets.UTF_8));f.getFD().sync();
            }
            Files.move(temp.toPath(),file(c,id).toPath(),StandardCopyOption.ATOMIC_MOVE);
        }finally{temp.delete();}
        PressureSync.retry(c);
    }
}
