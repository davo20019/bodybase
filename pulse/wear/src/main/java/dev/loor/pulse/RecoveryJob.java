package dev.loor.pulse;

import android.app.job.*;
import android.content.*;
import android.os.*;

/** A bounded, retryable upload to the existing paired receiver. Never starts sensors. */
public final class RecoveryJob extends JobService {
    private static final int ID=848;
    private static RecoveryJob running;
    private final Handler main=new Handler(Looper.getMainLooper());
    private JobParameters job;
    private WifiLink link;
    private long deadline;

    static void reconnected(Context c){
        if(running==null&&PulseService.active==null&&!DirectActivity.busy
                &&!WifiLink.drained(c.getDir("outbox",0)))schedule(c);
    }
    static void schedule(Context c){
        if(!NightSchedule.paired(c))return;
        c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(ID,new ComponentName(c,RecoveryJob.class))
            .setMinimumLatency(5000).setOverrideDeadline(60000)
            .setBackoffCriteria(5*60000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
    }
    // No override deadline here: an unfinished night can wait for external power.
    static void whenCharging(Context c){
        if(!NightSchedule.paired(c))return;
        c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(ID,new ComponentName(c,RecoveryJob.class))
            .setRequiresCharging(true).setMinimumLatency(5000)
            .setBackoffCriteria(5*60000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
    }
    // BatteryManager.isCharging() can lag behind the actual power connection at boot.
    static boolean powered(Context context){
        var state=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return state!=null && state.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0;
    }
    static void yieldToUser(){
        if(running!=null)running.finish(true);
    }
    @Override public boolean onStartJob(JobParameters params){
        job=params;
        running=this;
        deadline=SystemClock.elapsedRealtime()+100000;
        main.post(this::tick);
        return true;
    }
    private void tick(){
        if(!WatchApp.ready.isDone()){
            if(SystemClock.elapsedRealtime()>=deadline){finish(true);return;}
            main.postDelayed(this::tick,500);
            return;
        }
        if(!NightSchedule.paired(this)){finish(false);return;}
        try{
            var blocked=WatchApp.ready.get();
            var queued=getDir("outbox",0).listFiles(f->!blocked.contains(f)&&
                NightBlock.queued(f));
            if(queued==null||queued.length==0){finish(queued==null);return;}
        }catch(java.util.concurrent.ExecutionException|InterruptedException e){finish(true);return;}
        var battery=getSystemService(BatteryManager.class);
        int level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        long now=SystemClock.elapsedRealtime();
        if(!PhonePair.idle(this)||now>=deadline||(level>=0&&level<=15&&!powered(this))){
            finish(true);return;
        }
        if(link==null){
            link=new WifiLink(this);
            try{link.open();}catch(RuntimeException e){finish(true);return;}
        }
        link.emit(now,0,0);
        main.postDelayed(this::tick,1000);
    }
    private void close(){
        main.removeCallbacksAndMessages(null);
        if(link!=null){link.close();link=null;}
        running=null;
    }
    private void finish(boolean retry){
        close();
        MainActivity.stateChanged();
        jobFinished(job,retry);
    }
    @Override public boolean onStopJob(JobParameters params){
        close();
        return true;
    }
}
