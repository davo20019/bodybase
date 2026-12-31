package dev.loor.night;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Shares the persisted Wi-Fi retry job, never the cuff's delivery state. */
final class GlucoseSync {
    private static final ExecutorService writer=Executors.newSingleThreadExecutor();
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static File root(Context c){return new File(c.getNoBackupFilesDir(),"glucose");}
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("glucose_sync",Context.MODE_PRIVATE);}
    static File[] pending(Context c){
        File[] files=root(c).listFiles((dir,name)->name.endsWith(".json"));
        return files==null?new File[0]:files;
    }
    static boolean owns(Context c, File file){return root(c).equals(file.getParentFile());}

    static void enqueue(Context context,Glucose reading,Consumer<String> callback){
        enqueue(context,reading,UUID.randomUUID().toString(),0,callback);
    }
    static void enqueue(Context context,Glucose reading,String entry,int revision,Consumer<String> callback){
        Context c=context.getApplicationContext();
        writer.execute(()->{
            String id=UUID.randomUUID()+".json";
            boolean ok=false;
            File tmp=null;
            try{
                File dir=root(c);
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                tmp=File.createTempFile("entry-",".tmp",dir);
                try(FileOutputStream stream=new FileOutputStream(tmp)){
                    String text=reading.json();
                    if(PhoneHost.LOCAL)text=new org.json.JSONObject(text).put("kind","glucose-v2")
                        .put("id",entry).put("revision",revision).toString();
                    stream.write(text.getBytes(StandardCharsets.UTF_8));
                    stream.getFD().sync();
                }
                synchronized(GlucoseSync.class){
                    Files.move(tmp.toPath(),new File(dir,id).toPath(),StandardCopyOption.ATOMIC_MOVE);
                    prefs(c).edit().putString("latest",id).remove("confirmed").commit();
                }
                ok=true;
                Latest.note(c,"glucose",reading.at,Integer.toString(reading.value));
            }catch(IOException|org.json.JSONException ignored){
                // Never print a reading or include it in an error message.
            }finally{if(tmp!=null)tmp.delete();}
            String result=ok?id:null;
            main.post(()->callback.accept(result));
            if(ok)PressureSync.retry(c);
        });
    }

    // Called only for a 0x02 response to this specific file on the pinned TLS socket.
    static synchronized void acknowledge(Context c,File file)throws IOException{
        SharedPreferences p=prefs(c);
        if(file.getName().equals(p.getString("latest",null))){
            if(!p.edit().putString("confirmed",file.getName()).commit())throw new IOException();
        }
        Files.delete(file.toPath());
    }
    static boolean confirmed(Context c,String id){
        SharedPreferences p=prefs(c);
        return id!=null&&id.equals(p.getString("confirmed",null));
    }
}
