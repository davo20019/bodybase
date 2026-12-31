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
    static void cuff(Context context,long at){
        Context app=context.getApplicationContext();
        worker.execute(()->{
            try{
                if(!PhoneHost.LOCAL || PhoneHost.paused(app) || GuestMode.get(app).state().active()
                    || (at!=0&&!PressureSync.prefs(app).getBoolean("watchEcg",true)))return;
                String target=PhoneHost.call(app,"cuff_ticket",Long.toString(at));
                if(GuestMode.get(app).state().active())return;
                if(target.isEmpty()){
                    if(at==0)testFailure(app);
                    return;
                }
                Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(target))
                    .setPackage("dev.loor.pulse").addCategory(Intent.CATEGORY_BROWSABLE);
                new RemoteActivityHelper(app,app.getMainExecutor()).startRemoteActivity(view,null)
                    .get(10,TimeUnit.SECONDS);
            }catch(Exception | LinkageError unavailable){
                if(at==0)testFailure(app);
            }
        });
    }
    private static void testFailure(Context app){
        app.getMainExecutor().execute(()->android.widget.Toast.makeText(app,
            "Couldn’t send test. Check the watch connection and pairing.",android.widget.Toast.LENGTH_LONG).show());
    }
    static void workout(Context context,String action,String id){
        Context app=context.getApplicationContext();
        worker.execute(()->{
            try{
                String target=PhoneHost.call(app,"workout_ticket",action,id);
                Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE);
                new RemoteActivityHelper(app,app.getMainExecutor()).startRemoteActivity(view,null).get(10,TimeUnit.SECONDS);
            }catch(Exception | LinkageError ignored){ /* A missing pulse stays missing. */ }
        });
    }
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
        status=(PhoneHost.LOCAL?"Contacting watch…":"Contacting Mac and watch…");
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
