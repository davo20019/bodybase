package dev.loor.night;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import androidx.wear.remote.interactions.RemoteActivityHelper;
import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Optional hint only. No new foreground service, wake lock, content access or sensor. */
public final class MorningApp extends Application {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final MorningUse use=new MorningUse();
    private final Runnable probe=this::sample;
    private boolean sending,registered;
    private long retry;

    private SharedPreferences prefs(){return getSharedPreferences("controls",0);}
    static boolean enabled(Context c){return c.getSharedPreferences("controls",0).getBoolean("morningHint",true);}
    static void enable(Context c,boolean on){
        MorningApp app=(MorningApp)c.getApplicationContext();
        app.prefs().edit().putBoolean("morningHint",on).apply();
        app.plan(true);
    }
    private boolean active(ZonedDateTime time){
        return enabled(this) && time.getHour()>=6 && time.getHour()<9
            && prefs().getLong("lastHint",-1)!=time.toLocalDate().toEpochDay()
            && (PhoneHost.LOCAL?getSharedPreferences("controls",0).getBoolean("together",false):getSharedPreferences("mac",0).contains("token"));
    }
    private boolean unlocked(){
        return getSystemService(PowerManager.class).isInteractive()
            && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }
    private final BroadcastReceiver screen=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(Intent.ACTION_SCREEN_OFF.equals(i.getAction())){
                main.removeCallbacks(probe);use.reset();
            }else sample();
        }
    };
    @Override public void onCreate(){
        super.onCreate();
        PhoneHost.initialize(this);
        GymStore.recover(this);
        plan(false);
    }
    public static final class MorningAlarm extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent i){
            ((MorningApp)c.getApplicationContext()).plan(!"dev.loor.night.MORNING".equals(i.getAction()));
        }
    }
    private void plan(boolean reset){
        if(reset){use.reset();retry=0;}
        main.removeCallbacks(probe);
        ZonedDateTime time=ZonedDateTime.now();
        AlarmManager alarms=getSystemService(AlarmManager.class);
        PendingIntent alarm=PendingIntent.getBroadcast(this,8410,
            new Intent(this,MorningAlarm.class).setAction("dev.loor.night.MORNING"),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        boolean watch=active(time);
        if(registered && !watch){unregisterReceiver(screen);registered=false;use.reset();}
        if(!enabled(this)){alarms.cancel(alarm);return;}
        // Non-wakeup backstop if Android reclaims the process. No exact alarm access.
        ZonedDateTime next=time.toLocalDate().atTime(6,0).atZone(time.getZone());
        if(!time.isBefore(next))next=next.plusDays(1);
        if(watch)next=time.plusMinutes(15);
        alarms.setWindow(AlarmManager.RTC,next.toInstant().toEpochMilli(),600000L,alarm);
        if(!watch)return;
        if(!registered){
            IntentFilter filter=new IntentFilter(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            if(Build.VERSION.SDK_INT>=33)registerReceiver(screen,filter,RECEIVER_NOT_EXPORTED);
            else registerReceiver(screen,filter);
            registered=true;
        }
        sample();
    }
    private void sample(){
        main.removeCallbacks(probe);
        ZonedDateTime time=ZonedDateTime.now();
        if(!active(time)){plan(true);return;}
        long now=SystemClock.elapsedRealtime(),day=time.toLocalDate().toEpochDay();
        boolean on=unlocked();
        boolean ready=use.check(now,day,time.getHour(),on);
        if(!on)return;
        main.postDelayed(probe,30000L);
        if(!ready || sending || now<retry)return;
        sending=true;
        int token=use.token();
        WatchControl.worker.execute(()->{
            try{
                String key=UUID.randomUUID().toString().replace("-","");
                String signed=Push.command(this,"wake/"+key);
                main.post(()->deliver(signed,token,day,now));
            }catch(Exception | LinkageError e){main.post(()->complete(false,day));}
        });
    }
    private void deliver(String signed,int token,long day,long sent){
        ZonedDateTime time=ZonedDateTime.now();
        if(token!=use.token() || !active(time) || !unlocked() ||
            day!=time.toLocalDate().toEpochDay() || SystemClock.elapsedRealtime()-sent>30000L){
            sending=false;return;
        }
        Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(signed)).addCategory(Intent.CATEGORY_BROWSABLE);
        WatchControl.worker.execute(()->{
            try{
                new RemoteActivityHelper(this,getMainExecutor()).startRemoteActivity(view,null).get(10,TimeUnit.SECONDS);
                main.post(()->complete(true,day));
            }catch(Exception | LinkageError e){main.post(()->complete(false,day));}
        });
    }
    private void complete(boolean sent,long day){
        sending=false;
        if(sent){
            prefs().edit().putLong("lastHint",day).apply();
            plan(true);
        }else retry=SystemClock.elapsedRealtime()+120000L;
    }
}
