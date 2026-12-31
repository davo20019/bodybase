package dev.loor.night;

import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.*;
import android.os.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.security.MessageDigest;

@android.annotation.TargetApi(34)
public final class OxygenJob extends JobService {
    private static final int REGULAR=8301,NOW=8302;
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Map<Integer,Run> jobs=new HashMap<>();
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("oxygen_sync",0);}
    static boolean enabled(Context c){return prefs(c).getBoolean("enabled",false);}
    static boolean allowed(Context c,String permission){return c.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;}
    static boolean ready(Context c){
        return enabled(c)&&allowed(c,OxygenReader.READ)&&allowed(c,OxygenReader.BACKGROUND)
            &&(PhoneHost.LOCAL||c.getSharedPreferences("mac",0).contains("token"));
    }
    private static JobInfo.Builder spec(Context c,int id){
        NetworkRequest wifi=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
        return new JobInfo.Builder(id,new ComponentName(c,OxygenJob.class)).setRequiredNetwork(PhoneHost.LOCAL?null:wifi);
    }
    static boolean enable(Context c){
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(!allowed(c,OxygenReader.READ)||!allowed(c,OxygenReader.BACKGROUND)||!(PhoneHost.LOCAL||c.getSharedPreferences("mac",0).contains("token")))return false;
        try{
            if(scheduler.schedule(spec(c,REGULAR).setPersisted(true).setPeriodic(3600000L).build())!=JobScheduler.RESULT_SUCCESS)return false;
            prefs(c).edit().putBoolean("enabled",true).putString("first",SyncWindow.completed(ZonedDateTime.now()).toString())
                .putString("state",(PhoneHost.LOCAL?"Waiting for local import":"Waiting for Wi-Fi")).apply();
            request(c);
            return true;
        }catch(RuntimeException e){disable(c);return false;}
    }
    static void request(Context c){
        if(!ready(c))return;
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler.getPendingJob(NOW)==null)
            scheduler.schedule(spec(c,NOW).setMinimumLatency(0).build());
    }
    static void disable(Context c){
        prefs(c).edit().clear().apply();
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        scheduler.cancel(REGULAR);scheduler.cancel(NOW);
    }
    static String status(Context c){
        if(!enabled(c))return "Read only · Automatic sync off";
        if(!ready(c))return "Sync paused · Check Health Connect permissions";
        return prefs(c).getString("state",(PhoneHost.LOCAL?"Waiting for local import":"Waiting for Wi-Fi"));
    }
    @Override public boolean onStartJob(JobParameters params){
        if(!ready(this))return false;
        Run run=new Run(params);
        jobs.put(params.getJobId(),run);
        getMainExecutor().execute(run::next);
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){
        Run run=jobs.remove(params.getJobId());
        if(run!=null)run.stopped=true;
        return ready(this);
    }
    private final class Run {
        final JobParameters params;
        final Context c=getApplicationContext();
        final SharedPreferences settings=prefs(c);
        final Iterator<SyncWindow> nights;
        volatile boolean stopped;
        final ArrayList<String> results=new ArrayList<>();
        volatile boolean failed;
        Run(JobParameters p){
            params=p;
            nights=SyncWindow.recent(ZonedDateTime.now(),LocalDate.parse(settings.getString("first",LocalDate.now().toString()))).iterator();
        }
        void next(){
            if(stopped)return;
            if(!ready(c)||!nights.hasNext()){
                if(ready(c)){
                    String stamp=LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
                    String text=String.join("\n",results)+(failed?"\nSome checks pending · Will retry":"");
                    settings.edit().putString("state",stamp+" · "+text).apply();
                }
                jobs.remove(params.getJobId());
                jobFinished(params,failed&&ready(c));
                return;
            }
            SyncWindow window=nights.next();
            String date=Instant.ofEpochMilli(window.start).atZone(ZoneId.systemDefault()).plusDays(1)
                .format(DateTimeFormatter.ofPattern("MMM d"));
            new OxygenReader(c,Instant.ofEpochMilli(window.start),Instant.ofEpochMilli(window.end),rows->{
                if(stopped)return; if(!ready(c)){next();return;}
                worker.execute(()->{
                    int n=rows==null?-1:rows.size();
                    String state=n<0?"Health Connect read failed":n==0?"No shared oxygen":(PhoneHost.LOCAL?"Saved on phone · ":"Mac saved ")+n+" oxygen readings";
                    if(n<0)failed=true;
                    try{
                        if(stopped)return; if(!ready(c)){getMainExecutor().execute(this::next);return;}
                        if(n>0){
                            String hash=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                                .digest(OxygenReader.encode(window.start,0,rows)));
                            String key="sent."+window.start;
                            if(!hash.equals(settings.getString(key,""))){
                                Push.sendPreview(c,OxygenReader.encode(window.start,window.end,rows));
                                if(!stopped && ready(c))settings.edit().putString(key,hash).apply();
                            }
                        }
                        if(!stopped && ready(c))Push.sendPreview(c,new org.json.JSONObject().put("kind","oxygen-check")
                            .put("start",window.start).put("end",window.end).put("count",n).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }catch(Exception ex){failed=true;state=(n>0?n+" shared":state)+(PhoneHost.LOCAL?" · Check local storage":" · Check Mac connection");}
                    for(SamsungSeries source:SamsungSeries.values())if(!stopped && ready(c) && source.enabled(c)){
                        try{
                            String info=source.read(c,window,true);
                            if(results.isEmpty()&&!stopped&&source.enabled(c))source.status(c,info);
                        }catch(Exception|LinkageError err){
                            if(results.isEmpty()&&!stopped&&source.enabled(c))source.status(c,SamsungSeries.failure(err));
                        }
                    }
                    results.add(date+" · "+state);
                    getMainExecutor().execute(()->extra(window,0));
                });
            }).read();
        }
        void extra(SyncWindow w,int i){
            if(stopped)return;
            if(i==Extras.size() || !ready(c)){next();return;}
            if(!Extras.active(c,i)){extra(w,i+1);return;}
            boolean latest=results.size()==1;
            Extras.fetch(c,i,w,rows->{
                if(stopped)return;
                worker.execute(()->{
                    try{
                        if(rows==null)failed=true;
                        else if(rows.length()>0 && !stopped && Extras.active(c,i)){
                            String key=Extras.types[i]+"."+w.start;
                            String hash=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                                .digest(rows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                            if(!hash.equals(settings.getString(key,""))){
                                Push.sendPreview(c,new org.json.JSONObject().put("kind",Extras.types[i]).put("start",w.start)
                                    .put("end",w.end).put("records",rows).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                if(!stopped && Extras.active(c,i))settings.edit().putString(key,hash).apply();
                            }
                        }
                        if(i==2&&!stopped&&Extras.active(c,i)){
                            Push.sendPreview(c,new org.json.JSONObject().put("kind","respiration-check")
                                .put("start",w.start).put("end",w.end).put("count",rows==null?-1:rows.length())
                                .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                        if(latest&&i==2&&!stopped&&Extras.active(c,i)){
                            String state=rows==null?"Read failed":rows.length()==0?"No Samsung readings shared":rows.length()+(PhoneHost.LOCAL?" readings saved on phone":" readings saved on Mac");
                            settings.edit().putString("rrState",state).apply();
                        }
                    }catch(Exception ex){
                        failed=true;
                        if(latest&&i==2&&!stopped)settings.edit().putString("rrState",(PhoneHost.LOCAL?"Retrying import":"Retrying Mac connection")).apply();
                    }
                    getMainExecutor().execute(()->extra(w,i+1));
                });
            });
        }
    }
}
