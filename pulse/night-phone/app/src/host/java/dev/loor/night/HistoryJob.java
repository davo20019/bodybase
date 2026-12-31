package dev.loor.night;

import android.app.job.*;
import android.content.*;
import java.util.concurrent.*;

/** Rebuild derived night reports and expire audio without a computer, network or microphone. */
public final class HistoryJob extends JobService {
    private static final int PERIODIC=8521, REFRESH=8522;
    private static final ExecutorService jobs=Executors.newSingleThreadExecutor();
    static void schedule(Context c,boolean soon){
        var scheduler=c.getSystemService(JobScheduler.class);
        int id=soon?REFRESH:PERIODIC;
        if(scheduler.getPendingJob(id)!=null)return;
        var builder=new JobInfo.Builder(id,new ComponentName(c,HistoryJob.class)).setPersisted(true);
        if(soon)builder.setMinimumLatency(30000);
        else builder.setPeriodic(TimeUnit.HOURS.toMillis(4));
        try{scheduler.schedule(builder.build());}catch(IllegalStateException ignored){}
    }
    private final java.util.Set<JobParameters> active=ConcurrentHashMap.newKeySet();
    public boolean onStartJob(JobParameters params){
        active.add(params);
        jobs.execute(()->{
            boolean failed=false;
            try{PhoneHost.call(this,"maintenance");}
            catch(RuntimeException e){failed=true;}
            if(active.remove(params))jobFinished(params,failed);
        });
        return true;
    }
    public boolean onStopJob(JobParameters params){
        active.remove(params);
        return true;
    }
}
