package dev.loor.night;

import android.app.*;
import android.app.job.*;
import android.content.*;

/** Optional reminders about missing watch uploads. Never evaluate the pulse rate. */
public final class DayPulseJob extends JobService {
    private static final int ID=8631;
    static final String CHANNEL="day_pulse_sync";
    private JobParameters running;

    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(CHANNEL,0);}
    static boolean enabled(Context c){return prefs(c).getBoolean("on",false);}
    static boolean notifications(Context c){
        var service=c.getSystemService(NotificationManager.class);
        var channel=service.getNotificationChannel(CHANNEL);
        return service.areNotificationsEnabled()&&(channel==null||channel.getImportance()!=NotificationManager.IMPORTANCE_NONE);
    }
    static boolean ready(Context c){
        return PhoneHost.LOCAL&&notifications(c);
    }
    static boolean enable(Context c){
        if(!ready(c))return false;
        try{
            var service=c.getSystemService(NotificationManager.class);
            service.createNotificationChannel(new NotificationChannel(CHANNEL,"Heart rate sync",NotificationManager.IMPORTANCE_DEFAULT));
            var spec=new JobInfo.Builder(ID,new ComponentName(c,DayPulseJob.class))
                .setPeriodic(30*DayPulse.MINUTE).setPersisted(true).build();
            if(c.getSystemService(JobScheduler.class).schedule(spec)!=JobScheduler.RESULT_SUCCESS)return false;
            prefs(c).edit().putBoolean("on",true).apply();
            return true;
        }catch(RuntimeException e){return false;}
    }
    static void disable(Context c){
        prefs(c).edit().clear().apply();
        c.getSystemService(JobScheduler.class).cancel(ID);
        c.getSystemService(NotificationManager.class).cancel(ID);
    }
    static String status(Context c){
        if(!enabled(c))return "Off";
        if(!ready(c))return "Paused · Check permissions and notifications";
        long at=prefs(c).getLong("checked",0);
        if(at==0)return "On · First background check pending";
        return "On · "+(prefs(c).getBoolean("failed",false)?"Read failed ":"Checked ")+Latest.when(c,at);
    }
    static void recovered(Context c,DayPulse day){
        if(!day.stale()&&prefs(c).getBoolean("sent",false)){
            c.getSystemService(NotificationManager.class).cancel(ID);
            prefs(c).edit().remove("sent").apply();
        }
    }
    @Override public boolean onStartJob(JobParameters job){
        if(!enabled(this)||!ready(this))return false;
        running=job;
        new DayPulseReader(this,day->{
            if(running!=job)return;
            running=null;
            try{
                if(!enabled(this)||!ready(this))return;
                prefs(this).edit().putLong("checked",System.currentTimeMillis()).putBoolean("failed",day==null).apply();
                if(day==null)return; // A failed read is never evidence of a gap.
                recovered(this,day);
                if(!day.stale()||prefs(this).getBoolean("sent",false))return;
                var open=PendingIntent.getActivity(this,ID,new Intent(this,DayPulseActivity.class),
                    PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
                var notice=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_watch)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true)
                    .setContentTitle("Check BodyReadout watch sync")
                    .setContentText("No watch samples received in the last 2 hours.")
                    .setStyle(new Notification.BigTextStyle().bigText("No watch samples received in the last 2 hours. Check watch fit, battery and Wi-Fi sync. This is a data reminder only."))
                    .build();
                getSystemService(NotificationManager.class).notify(ID,notice);
                prefs(this).edit().putBoolean("sent",true).apply();
            }catch(SecurityException ignored){
                // Notification permission changed during a check.
            }finally{jobFinished(job,false);}
        }).read();
        return true;
    }
    @Override public boolean onStopJob(JobParameters job){
        if(running==job)running=null;
        return false;
    }
}
