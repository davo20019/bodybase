package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import java.time.*;

/** Local alarm only. Never starts the phone, microphone or a live-pulse link. */
public final class NightSchedule extends BroadcastReceiver {
    static final String SKIN=Build.VERSION.SDK_INT>=36?"android.permission.health.READ_SKIN_TEMPERATURE":"android.permission.BODY_SENSORS";
    static final String HEART=Build.VERSION.SDK_INT>=36?"android.permission.health.READ_HEART_RATE":"android.permission.BODY_SENSORS";
    static final String BACKGROUND=Build.VERSION.SDK_INT>=36?"android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND":"android.permission.BODY_SENSORS_BACKGROUND";
    static final String RING="dev.loor.pulse.NIGHT_ALARM";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("night",0);}
    static boolean allowed(Context c,String name){return c.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED;}
    static boolean exact(Context c){return c.getSystemService(AlarmManager.class).canScheduleExactAlarms();}
    static boolean enabled(Context c){return prefs(c).getBoolean("scheduled",false);}
    static boolean paired(Context c){return c.getSharedPreferences("mac",0).contains("token");}
    static boolean ready(Context c){return paired(c)&&exact(c)&&allowed(c,HEART)&&allowed(c,BACKGROUND);}
    static NightWindow window(){return NightWindow.at(ZonedDateTime.now());}
    static void configure(Context c,boolean enable){
        if(PulseService.active!=null||DirectActivity.busy)return;
        var p=prefs(c).edit().putBoolean("scheduled",enable);
        if(enable){
            if(!prefs(c).contains("ibi"))p.putBoolean("ibi",true);
            if(!prefs(c).contains("skin"))p.putBoolean("skin",true);
            p.remove("measure").remove("handled").remove("quiet");
        }
        p.apply();
        plan(c,true);
    }
    static void plan(Context c,boolean catchUp){
        var am=c.getSystemService(AlarmManager.class);
        var alarm=PendingIntent.getBroadcast(c,83,new Intent(c,NightSchedule.class).setAction(RING),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        var p=prefs(c);
        if(!enabled(c)){
            am.cancel(alarm);p.edit().remove("next").apply();
            c.getSystemService(NotificationManager.class).cancel(83);return;
        }
        long now=System.currentTimeMillis();
        NightWindow w=window();
        boolean handled=p.getLong("handled",0)==w.start();
        long target=w.alarm(now,handled);
        if(catchUp&&w.canStart(now)&&!handled&&now+5000<w.end())target=now+5000;
        try{
            if(exact(c))am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,target,alarm);
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,target,alarm);
            p.edit().putLong("next",target).apply();
        }catch(RuntimeException e){p.edit().remove("next").apply();warn(c,"Check alarm access");}
    }
    static void warn(Context c,String reason){
        prefs(c).edit().putString("scheduleIssue",reason).apply();
        if(!allowed(c,"android.permission.POST_NOTIFICATIONS"))return;
        var nm=c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("night_setup","Night recording alerts",NotificationManager.IMPORTANCE_DEFAULT));
        var open=PendingIntent.getActivity(c,83,new Intent(c,NightSettings.class),PendingIntent.FLAG_IMMUTABLE);
        nm.notify(83,new Notification.Builder(c,"night_setup").setContentTitle("Check Night recording")
            .setSmallIcon(R.drawable.status_mark).setContentText(reason).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(open).build());
    }
    static void started(Context c){
        NightWindow w=window();
        if(!enabled(c)||!w.open(System.currentTimeMillis()))return;
        prefs(c).edit().putLong("handled",w.start()).remove("scheduleIssue").apply();
        c.getSystemService(NotificationManager.class).cancel(83);
        plan(c,false);
    }
    @Override public void onReceive(Context c,Intent intent){
        String action=intent.getAction();
        if(Intent.ACTION_BOOT_COMPLETED.equals(action)||Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
            RecoveryJob.schedule(c);
        if(!enabled(c))return;
        if(!RING.equals(intent.getAction())){plan(c,true);return;}
        long now=System.currentTimeMillis();
        NightWindow w=window();
        plan(c,false);
        if(!w.canStart(now)||prefs(c).getLong("handled",0)==w.start())return;
        var service=PulseService.active;
        if(service!=null){
            service.manageNight();
            return;
        }
        var battery=c.getSystemService(BatteryManager.class);
        int level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if(battery.isCharging()||DirectActivity.busy||level>=0&&level<=15)return;
        if(!ready(c)){warn(c,"Open Night setup to check access");return;}
        if(c.getDir("outbox",0).getUsableSpace()<100*1024*1024L){warn(c,"Check watch storage");return;}
        try{
            c.startForegroundService(new Intent(c,PulseService.class).putExtra("scheduled",true)
                .putExtra("wifi",true).putExtra("record",true).putExtra("night",true));
        }catch(RuntimeException e){warn(c,"Open BodyReadout and start Night");}
    }
}
