package dev.loor.night;

import android.app.*;
import android.content.*;
import java.time.ZonedDateTime;

/** Local user-requested alarms. Only resume the previously verified Air11. */
public final class AirSchedule extends BroadcastReceiver {
    private static final String ENABLED="airNight", SKIP="airSkip";
    private static final String SUMMARY="dev.loor.night.AIR_SUMMARY";
    private static final String ALARM="dev.loor.night.AIR_BOUNDARY";
    private static AirWindow window(){return new AirWindow(ZonedDateTime.now());}
    private static PendingIntent alarm(Context c){
        return PendingIntent.getBroadcast(c,414,new Intent(c,AirSchedule.class).setAction(ALARM),
            PendingIntent.FLAG_IMMUTABLE);
    }
    static boolean enabled(Context c){return AirStore.prefs(c).getBoolean(ENABLED,false);}
    static boolean permitted(Context c){return c.getSystemService(AlarmManager.class).canScheduleExactAlarms();}
    static boolean notifications(Context c){
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        NotificationChannel channel=nm.getNotificationChannel("air11");
        return nm.areNotificationsEnabled()&&(channel==null||channel.getImportance()!=NotificationManager.IMPORTANCE_NONE);
    }
    private static boolean paired(Context c){
        var p=AirStore.prefs(c);
        return p.contains("box")&&p.contains("iv")&&p.contains("address")&&p.getBoolean("tested",false);
    }
    static boolean ready(Context c){
        return enabled(c)&&paired(c)&&permitted(c)&&notifications(c)&&MeterService.allowed(c)
            &&window().eligible(System.currentTimeMillis(),AirStore.prefs(c).getLong(SKIP,-1));
    }
    static void set(Context c,boolean on){
        AirStore.prefs(c).edit().putBoolean(ENABLED,on&&paired(c)&&permitted(c)).remove(SKIP).apply();
        if(!on)AirService.endAutomatic();
        plan(c,on);
    }
    static void skipTonight(Context c){
        AirWindow w=window();
        if(!enabled(c)||!w.inside(System.currentTimeMillis()))return;
        AirStore.prefs(c).edit().putLong(SKIP,w.night).apply();
        plan(c,false);
    }
    // Bounded retries for an unavailable machine or a dropped live connection.
    // A retry replaces the boundary alarm and reinstates it before connecting.
    static boolean retry(Context c){
        if(!ready(c))return false;
        var p=AirStore.prefs(c);
        AirWindow w=window();
        int attempts=p.getLong("retryNight",-1)==w.night?p.getInt("retryCount",0):0;
        long when=System.currentTimeMillis()+15*60_000L;
        if(attempts>=2||!w.inside(when))return false;
        try{
            c.getSystemService(AlarmManager.class).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,alarm(c));
            p.edit().putLong("retryNight",w.night).putInt("retryCount",attempts+1).apply();
            return true;
        }catch(SecurityException e){return false;}
    }
    // First fetch after the overnight window. Refresh after the device's noon
    // reporting boundary, including recent days again in case of late updates.
    static ZonedDateTime nextRead(ZonedDateTime now){
        ZonedDateTime first=now.withHour(9).withMinute(5).withSecond(0).withNano(0);
        ZonedDateTime second=first.withHour(13).withMinute(15);
        return now.isBefore(first)?first:now.isBefore(second)?second:first.plusDays(1);
    }
    private static void scheduleRead(Context c){
        AlarmManager alarms=c.getSystemService(AlarmManager.class);
        PendingIntent sync=PendingIntent.getBroadcast(c,415,new Intent(c,AirSchedule.class).setAction(SUMMARY),
            PendingIntent.FLAG_IMMUTABLE);
        alarms.cancel(sync);
        if(!enabled(c)||!paired(c)||!permitted(c))return;
        try{
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                nextRead(ZonedDateTime.now()).toInstant().toEpochMilli(),sync);
        }catch(SecurityException ignored){/* permission revoked */}
    }
    static void plan(Context c,boolean startNow){
        scheduleRead(c);
        AlarmManager alarms=c.getSystemService(AlarmManager.class);
        PendingIntent pi=alarm(c);
        alarms.cancel(pi);
        if(!enabled(c)||!paired(c)||!permitted(c))return;
        AirWindow w=window();
        long now=System.currentTimeMillis(), skip=AirStore.prefs(c).getLong(SKIP,-1);
        long at=w.boundary(now,skip);
        // A boot or time change inside the window restores scheduling first.
        // The foreground service starts from the user-requested exact alarm.
        if(!startNow&&!AirService.active&&w.eligible(now,skip))at=Math.min(at,now+5000);
        try{
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi);
        }catch(SecurityException e){
            AirStore.prefs(c).edit().putBoolean(ENABLED,false).apply();
            AirService.state="Allow Alarms & reminders to resume automatic recording";
            return;
        }
        if(!w.inside(now)){AirService.endAutomatic();return;}
        if(!startNow||!w.eligible(now,skip)||AirService.active)return;
        if(!ready(c)){AirService.state="Automatic start missed · Check Nearby devices and notifications";return;}
        try{
            c.startForegroundService(new Intent(c,AirService.class).putExtra("automatic",true)
                .putExtra("test",false).putExtra("address",AirStore.prefs(c).getString("address","")));
        }catch(RuntimeException e){AirService.state="Automatic start unavailable · Start manually";}
    }
    @Override public void onReceive(Context c,Intent i){
        if(!enabled(c))return;
        if(SUMMARY.equals(i.getAction())){
            scheduleRead(c);
            if(paired(c)&&permitted(c)&&MeterService.allowed(c)&&notifications(c)&&!AirService.active)
                AirService.fetch(c);
        }else plan(c,ALARM.equals(i.getAction()));
    }
}
