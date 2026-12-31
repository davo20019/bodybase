package dev.loor.night;

import android.content.*;
import android.os.*;
import android.net.Uri;
import androidx.wear.remote.interactions.RemoteActivityHelper;
import org.json.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** One explicitly armed measurement. A late BLE upload alone cannot start a session. */
final class CuffSession {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static String id="",message="";
    private static long start,elapsed,finish,finishElapsed,guest,created,accepted;
    private static boolean stopped;
    private static final String[] positions={"cuff","watch","ring"};
    static String position(Context c,String key){
        return PressureSync.prefs(c).getString("side_"+key,"unknown");
    }
    static synchronized String label(){return message;}
    static synchronized int phase(){return id.isEmpty()?0:start==0?1:finish==0?2:3;}
    static synchronized void advance(Context c){
        c=c.getApplicationContext();
        if(GuestMode.get(c).state().active()||PhoneHost.paused(c))return;
        if(id.isEmpty()){
            id=UUID.randomUUID().toString().replace("-","");
            created=SystemClock.elapsedRealtime();
            guest=GuestMode.get(c).state().id();start=finish=accepted=0;stopped=false;
            message="Wait for Ready on the watch. Mark start just before pressing START on the cuff.";
            send(c,"prepare",id);
            String key=id;
            final Context app=c;
            main.postDelayed(()->expire(app,key),180000);
        }else if(start==0){
            elapsed=SystemClock.elapsedRealtime();start=System.currentTimeMillis();
            message="Stay still. Mark the end when the cuff shows its result.";
        }else if(finish==0){
            finish=System.currentTimeMillis();finishElapsed=SystemClock.elapsedRealtime();
            if(!stopped)send(c,"finish",id);
            stopped=true;
            if(!stable()){cancel(c);message="Clock changed. Timing unavailable.";return;}
            saveBounds(c);
            if(accepted!=0)complete();
            else message="Waiting for the cuff to sync. A delayed reading may have uncertain timing.";
        }
    }
    private static boolean stable(){
        return finish>start && finish-start<=180000 && Math.abs((finish-start)-(finishElapsed-elapsed))<500;
    }
    private static void saveBounds(Context c){
        String key=id,a=""+start,b=""+finish,m=""+elapsed,n=""+finishElapsed;
        WatchControl.worker.execute(()->{
            try{PhoneHost.call(c,"cuff_bounds",key,a,b,m,n);}
            catch(RuntimeException ex){synchronized(CuffSession.class){if(id.equals(key)||id.isEmpty())message="Could not save timing markers.";}}
        });
    }
    private static void complete(){
        id="";message="Cuff reading received. Watch results update after sync.";
    }
    private static synchronized void expire(Context c,String key){
        if(id.equals(key)){
            if(!stopped)send(c,"cancel",id);
            id="";message="Session expired. Incomplete timing stays unknown.";
        }
    }
    static synchronized void cancel(Context c){
        if(!id.isEmpty()&&!stopped)send(c.getApplicationContext(),"cancel",id);
        id="";message="";
    }
    static synchronized String payload(Context c,Pressure r,Integer features,boolean intermediate){
        if(!PhoneHost.LOCAL)return r.json();
        try{
            var record=new JSONObject(r.json());
            var meta=new JSONObject().put("received",r.receivedAt).put("version",1)
                .put("features",features==null?JSONObject.NULL:features)
                .put("status",r.status==null?JSONObject.NULL:r.status)
                .put("intermediate",intermediate);
            for(String name:positions)meta.put(name,position(c,name));
            if(!id.isEmpty()&&guest==GuestMode.get(c).state().id()&&start!=0
                &&SystemClock.elapsedRealtime()-created<180000
                &&Math.abs((r.receivedAt-start)-(SystemClock.elapsedRealtime()-elapsed))<1000
                &&r.at>=start-1000 && r.at<=r.receivedAt+1000 && (finish==0||r.at<=finish+1000)){
                meta.put("session",id).put("start",start);
            }
            if(features!=null&&(features&4)==0&&!Boolean.TRUE.equals(r.irregular))
                record.put("irregular",JSONObject.NULL);
            return record.put("context",meta).toString();
        }catch(JSONException|RuntimeException e){return r.json();}
    }
    static synchronized void committed(Context c,JSONObject row)throws JSONException{
        JSONObject meta=row.optJSONObject("context");
        if(id.isEmpty()||meta==null||!id.equals(meta.optString("session"))||accepted!=0)return;
        if(GuestMode.get(c).state().active()){cancel(c);return;}
        accepted=row.getLong("at");
        if(!stopped)send(c,"finish",id);
        stopped=true;
        if(finish!=0)complete();
        else message="Cuff synced. Mark the end if the measurement has finished.";
    }
    private static void send(Context app,String action,String key){
        WatchControl.worker.execute(()->{
            try{
                if(action.equals("prepare")&&GuestMode.get(app).state().active())return;
                String target=PhoneHost.call(app,"cuff_command",action,key);
                if(target.isEmpty())throw new IllegalStateException();
                Intent intent=new Intent(Intent.ACTION_VIEW,Uri.parse(target)).setPackage("dev.loor.pulse")
                        .addCategory(Intent.CATEGORY_BROWSABLE);
                new RemoteActivityHelper(app,app.getMainExecutor()).startRemoteActivity(intent,null).get(6,TimeUnit.SECONDS);
            }catch(Exception|LinkageError ex){
                synchronized(CuffSession.class){
                    if(id.equals(key))message="Watch unavailable. Check pairing or cancel. Cuff readings still sync.";
                }
            }
        });
    }
}
