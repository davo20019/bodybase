package dev.loor.night;

import android.app.job.*;
import android.content.*;
import android.net.*;
import java.util.concurrent.*;

/** Sends phone use to the paired Mac a few times a day, on Wi-Fi only. */
public final class UsageJob extends JobService {
    private static final int REGULAR=8501,NOW=8502;
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static JobInfo.Builder spec(Context c,int id){
        return new JobInfo.Builder(id,new ComponentName(c,UsageJob.class)).setPersisted(true).setRequiredNetwork(PhoneHost.LOCAL?null:
            new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build());
    }
    static void plan(Context c){
        var jobs=c.getSystemService(JobScheduler.class);
        if(!UsageLog.enabled(c))jobs.cancel(REGULAR);
        else if(jobs.getPendingJob(REGULAR)==null)jobs.schedule(spec(c,REGULAR).setPeriodic(4*3600000L).build());
        now(c);
    }
    static void now(Context c){
        if(!UsageLog.ready(c)&&!UsageLog.owes(c))return;
        var jobs=c.getSystemService(JobScheduler.class);
        if(jobs.getPendingJob(NOW)==null)jobs.schedule(spec(c,NOW).setMinimumLatency(0).build());
    }
    @Override public boolean onStartJob(JobParameters params){
        Context c=getApplicationContext();
        if(!UsageLog.ready(c)&&!UsageLog.owes(c))return false;
        worker.execute(()->{
            boolean again=false;
            // Never print app names or include them in an error message.
            try{UsageLog.send(c);}catch(Exception e){again=true;}
            boolean retry=again||UsageLog.owes(c);
            getMainExecutor().execute(()->jobFinished(params,retry));
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){return true;}
}
