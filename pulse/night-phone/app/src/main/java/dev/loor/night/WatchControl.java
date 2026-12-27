package dev.loor.night;
import android.content.*;
import android.net.Uri;
import androidx.wear.remote.interactions.RemoteActivityHelper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;

final class WatchControl {
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    static volatile String status="";
    static String id;
    static void start(Context c){
        id=UUID.randomUUID().toString().replace("-","");
        request(c,"start",id);
    }
    static void stop(Context c){
        if(id==null)return;
        request(c,"stop",id);
        id=null;
    }
    static void request(Context context,String action,String key){
        Context c=context.getApplicationContext();
        status="Contacting Mac and watch…";
        worker.execute(()->{
            try{
                if(action.equals("start") && !Listen.running)return;
                String target=Push.command(c,action+"/"+key);
                if(action.equals("start") && !Listen.running)return;
                Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE);
                new RemoteActivityHelper(c,c.getMainExecutor()).startRemoteActivity(view,null).get(10,TimeUnit.SECONDS);
                status=action.equals("start")?"Started. Your watch should say Sleep.":"Stopped. Your watch is sending its data.";
            }catch(Exception | LinkageError ex){
                status=action.equals("start")?"The watch didn’t answer. On the watch, tap Record my sleep.":"The watch didn’t answer. If it is still recording, tap Stop on it.";
            }
        });
    }
}
