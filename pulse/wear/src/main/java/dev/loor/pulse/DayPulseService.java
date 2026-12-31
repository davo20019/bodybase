package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;
import dev.loor.brand.PulseStore;
import dev.loor.brand.PulseWindow;
import java.util.List;
import java.util.concurrent.*;

/** Own sensor registration. Independent of Night, workouts, the display and phone connectivity. */
public final class DayPulseService extends Service implements SensorEventListener {
    private static final int ID=865;
    private static final String CHANNEL="wrist_minutes";
    private static final ExecutorService writer=Executors.newSingleThreadExecutor();
    private static final ExecutorService uploads=Executors.newSingleThreadExecutor();
    static volatile DayPulseService active;
    static SharedPreferences prefs(Context c){return c.getSharedPreferences(CHANNEL,0);}
    static boolean enabled(Context c){return prefs(c).getBoolean("on",false);}
    static boolean permitted(Context c){
        return NightSchedule.allowed(c,NightSchedule.HEART)&&NightSchedule.allowed(c,NightSchedule.BACKGROUND);
    }
    private final Handler main=new Handler(Looper.getMainLooper());
    private SensorManager manager;
    private boolean registered,listening,paused;
    private static boolean ecg;
    static void ecgActive(boolean enabled){
        ecg=enabled;
        DayPulseService s=active;
        if(s==null||s.closed)return;
        if(enabled&&s.listening){
            s.manager.unregisterListener(s);
            s.listening=false;
        }else if(!enabled&&!s.listening)s.listen();
    }
    private SyncPower trial;
    void interruptTrial(){if(trial!=null)trial.end("other_recording");}
    void armTrial(String ip){
        if(paused||trial==null||uploading||!trial.prepare(ip))return;
        uploads.execute(()->{
            boolean ok=false;
            try{StrengthLink.verifyWifi(this,ip);ok=true;}catch(Exception ignored){}
            boolean verified=ok;
            main.post(()->{
                if(!verified||closed||paused){trial.end("wifi_unavailable");return;}
                trial.ready();
            });
        });
    }
    @Override protected void dump(java.io.FileDescriptor fd,java.io.PrintWriter out,String[] args){
        if(trial!=null)out.println(trial.report());
    }
    private volatile boolean closed,uploading;
    private long minute=-1,attempt=-1;
    private final DayTransfer transfer=new DayTransfer();
    private boolean due(){
        if(attempt<0)return true;
        long elapsed=SystemClock.elapsedRealtime()-attempt;
        if(elapsed<15*PulseWindow.MINUTE)return false;
        return transfer.due(elapsed,getSystemService(PowerManager.class).isInteractive(),trial.measuring());
    }
    private String state="";
    static void start(Context c){
        c.startForegroundService(new Intent(c,DayPulseService.class));
    }
    static void stop(Context c){
        prefs(c).edit().putBoolean("on",false).apply();
        c.stopService(new Intent(c,DayPulseService.class));
    }
    public IBinder onBind(Intent intent){return null;}
    private Notification notification(String status){
        var open=PendingIntent.getActivity(this,ID,new Intent(this,DayPulseSettings.class),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.status_mark)
            .setContentTitle("All-day heart rate").setContentText(status).setContentIntent(open)
            .setShowWhen(false).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
    }
    private void status(String text){
        if(text.equals(state))return;
        state=text;
        prefs(this).edit().putString("state",text).apply();
        getSystemService(NotificationManager.class).notify(ID,notification(text));
    }
    private final BroadcastReceiver battery=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent data){
            int level=data.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
            boolean plugged=data.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0;
            boolean low=level>=0&&level<=NightPower.RESERVE;
            paused=plugged||low;
            if(paused){
                if(trial!=null)trial.end("paused");
                if(listening)manager.unregisterListener(DayPulseService.this);
                listening=false;
                status(plugged?"Paused while charging":"Paused at low battery");
            }else if(!listening)listen();
        }
    };
    private void listen(){
        if(paused||closed||ecg)return;
        if(!permitted(this)){status("Check heart rate access");stopSelf();return;}
        try{
            var sensor=manager.getDefaultSensor(Sensor.TYPE_HEART_RATE);
            listening=sensor!=null&&manager.registerListener(this,sensor,SensorManager.SENSOR_DELAY_NORMAL,30_000_000);
        }catch(RuntimeException e){listening=false;}
        status(listening?"Waiting for wrist signal":"Sensor unavailable · Retrying");
    }
    private final Runnable check=new Runnable(){
        public void run(){
            if(closed)return;
            if(!paused&&!listening)listen();
            if(listening&&System.currentTimeMillis()-prefs(DayPulseService.this).getLong("sample",0)>5*PulseWindow.MINUTE)
                status("Waiting for wrist signal");
            main.postDelayed(this,2*PulseWindow.MINUTE);
        }
    };
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(!enabled(this)||!permitted(this)){stopSelf();return START_NOT_STICKY;}
        if(registered)return START_STICKY;
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"All-day sensor",NotificationManager.IMPORTANCE_LOW));
        try{
            startForeground(ID,notification("Checking watch"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
        }catch(RuntimeException e){resumeNotice(this);stopSelf();return START_NOT_STICKY;}
        manager=getSystemService(SensorManager.class);
        trial=new SyncPower(this);
        active=this;
        registered=true;
        registerReceiver(battery,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        main.postDelayed(check,2*PulseWindow.MINUTE);
        main.postDelayed(()->{if(!paused&&attempt<0&&PhoneRadio.permitted(this))automatic();},5000);
        return START_STICKY;
    }
    @Override public void onAccuracyChanged(Sensor s,int a){}
    @Override public void onSensorChanged(SensorEvent event){
        if(!listening||closed||event.values.length==0)return;
        int bpm=PulseWindow.bpm(event.values[0],event.accuracy);
        long now=System.currentTimeMillis();
        long at=PulseWindow.time(now,SystemClock.elapsedRealtimeNanos(),event.timestamp);
        if(bpm==0||at<PulseWindow.start(now)||at/PulseWindow.MINUTE==minute)return;
        minute=at/PulseWindow.MINUTE;
        writer.execute(()->{
            try{
                PulseStore.get(this).save(List.of(new PulseWindow.Point(at,bpm)),now);
                main.post(()->{
                    if(closed)return;
                    var p=prefs(this);
                    if(at>p.getLong("sample",0))p.edit().putLong("sample",at).putInt("bpm",bpm).apply();
                    if(!paused)status("Recording wrist pulse");
                    if(!paused&&due())automatic();
                });
            }catch(RuntimeException e){main.post(()->{if(!closed)status("Check watch storage");});}
        });
    }
    void reconnected(){
        var p=prefs(this);
        if(!paused && !trial.measuring() && p.getLong("sample",0)>p.getLong("sent",0)
                && (attempt<0 || transfer.reconnect(SystemClock.elapsedRealtime()-attempt)))automatic();
    }
    private void automatic(){
        var owner=PulseService.active;
        if(owner!=null && owner.coordinatesDayPulse())return;
        send(null,false);
    }
    void sync(){send(null,true);}
    void summary(PulseService owner){
        if(owner!=PulseService.active || paused || owner.closing || !owner.coordinatesDayPulse())return;
        send(owner,false);
    }
    private void send(PulseService owner,boolean manual){
        if(closed||uploading||!Look.toPhone(this))return;
        var p=prefs(this);
        String cert=p.getString("receiver","");
        if(cert.isEmpty()||!cert.equals(getSharedPreferences("mac",0).getString("cert","")))return;
        long shareAfter=p.getLong("shareAfter",0);
        if(owner!=null){
            owner.keepAwake();
            owner.summaryActive=true;
        }
        uploading=true;
        attempt=SystemClock.elapsedRealtime();
        boolean full=manual || trial.measuring();
        long started=attempt;
        char route=owner==null?trial.begin():'-';
        String testWifi=route=='W'?trial.host():null;
        uploads.execute(()->{
            char saved='-';
            boolean attempted=false;
            try{
                long now=System.currentTimeMillis();
                var points=PulseStore.get(this).read(now);
                transfer.select(cert,points,now,full,shareAfter);
                if(closed||points.isEmpty())return;
                attempted=true;
                saved=StrengthLink.dayPulse(this,PulseWindow.encode(points),cert,testWifi);
                if(saved!='-'){
                    transfer.confirm(points);
                    long newest=points.get(points.size()-1).at();
                    main.post(()->{
                        if(cert.equals(p.getString("receiver",""))&&shareAfter==p.getLong("shareAfter",0))
                            p.edit().putLong("sent",newest).apply();
                    });
                }
            }catch(Exception ignored){
                // Retain the rolling window for the next authenticated exchange.
            }finally{
                char actual=saved;
                boolean sent=attempted;
                main.post(()->{
                    uploading=false;
                    if(sent && owner==null)transfer.result(actual!='-');
                    if(owner==null)trial.saved(route,actual);
                    else{
                        owner.summaryActive=false;
                        if(sent)owner.stats.summary(actual,SystemClock.elapsedRealtime()-started);
                    }
                });
            }
        });
    }
    @Override public void onDestroy(){
        closed=true;
        if(trial!=null)trial.end("stopped");
        if(active==this)active=null;
        if(registered)unregisterReceiver(battery);
        if(listening)manager.unregisterListener(this);
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    private static void resumeNotice(Context c){
        if(!NightSchedule.allowed(c,android.Manifest.permission.POST_NOTIFICATIONS))return;
        var nm=c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"All-day sensor",NotificationManager.IMPORTANCE_LOW));
        var open=PendingIntent.getActivity(c,ID,new Intent(c,DayPulseSettings.class),PendingIntent.FLAG_IMMUTABLE);
        nm.notify(ID,new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.status_mark)
            .setContentTitle("Resume all-day pulse").setContentIntent(open).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build());
    }
    public static final class Restore extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent intent){
            if(!enabled(c))return;
            if(!permitted(c)){resumeNotice(c);return;}
            try{start(c);}catch(RuntimeException e){resumeNotice(c);}
        }
    }
}
