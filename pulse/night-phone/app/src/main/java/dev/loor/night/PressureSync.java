package dev.loor.night;

import android.app.job.*;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Persisted Wi-Fi job for pressure, glucose, weight, breathing checks, meals, CPAP and portable workouts. Retain the original service name
 * and job ID so queued cuff uploads survive an upgrade. */
public final class PressureSync extends JobService {
    private static final int RETRY=8410;
    private static final ExecutorService sender=Executors.newSingleThreadExecutor();
    private static final ExecutorService writer=Executors.newSingleThreadExecutor();
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static boolean queued;
    private static final Object fastRetry=new Object(), burst=new Object();
    private static long delay=30000;

    static SharedPreferences prefs(Context c){return c.getSharedPreferences("cuff",MODE_PRIVATE);}
    private static File root(Context c){return new File(c.getNoBackupFilesDir(),"pressure");}
    private static File[] pending(Context c){
        File[] files=root(c).listFiles((d,name)->name.endsWith(".json"));
        return files==null?new File[0]:files;
    }
    /** Everything saved on this phone that the Mac has not confirmed yet. */
    static int waiting(Context c){return batch(c).length+MeterStore.get(c).pending()+ScaleStore.get(c).pending();}
    static int count(Context c){return pending(c).length;}

    private static File[] batch(Context c){
        var all=new ArrayList<File>();
        Collections.addAll(all,GlucoseSync.pending(c));
        Collections.addAll(all,pending(c));
        Collections.addAll(all,BreathSync.pending(c));
        Collections.addAll(all,AirStore.pending(c));
        Collections.addAll(all,MealQueue.pending(c));
        Collections.addAll(all,GymStore.pending(c));
        return all.toArray(new File[0]);
    }
    private static boolean hasPending(Context c){return GymStore.pending(c).length>0||AirStore.pending(c).length>0||MealQueue.pending(c).length>0||BreathSync.pending(c).length>0||count(c)>0||GlucoseSync.pending(c).length>0||MeterStore.get(c).pending()>0||ScaleStore.get(c).pending()>0;}

    static void receive(Context c,Pressure.Result r){receive(c,r,null,false);}
    static void receive(Context context, Pressure.Result result,Integer features,boolean intermediate){
        Context c=context.getApplicationContext();
        // Decide at receipt, before the async writer, latest reading, or either sync destination.
        try{
            if(GuestMode.get(c).skipCuff(result))return;
        }catch(RuntimeException e){
            prefs(c).edit().putBoolean("storageError",true).apply();
            return;
        }
        String payload=result.reading()==null?null:CuffSession.payload(c,result.reading(),features,intermediate);
        // Keep skips and saves in cuff delivery order, even when a file write is slow.
        writer.execute(()->{
            if(result.skip()!=null){
                prefs(c).edit().remove("skipped").putString("skipReason",result.skip().reason).apply();
                return;
            }
            Pressure reading=result.reading();
            File dir=root(c);
            File tmp=null;
            try{
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                tmp=File.createTempFile("cuff-", ".tmp",dir);
                try(FileOutputStream stream=new FileOutputStream(tmp)){
                    stream.write(payload.getBytes(StandardCharsets.UTF_8));
                    stream.getFD().sync();
                }
                Files.move(tmp.toPath(),new File(dir,UUID.randomUUID()+".json").toPath(),
                    StandardCopyOption.ATOMIC_MOVE);
                prefs(c).edit().remove("skipped").remove("skipReason").putBoolean("storageError",false).apply();
                Latest.note(c,"pressure",reading.at,reading.systolic+"/"+reading.diastolic);
                schedule(c);
                main.removeCallbacksAndMessages(burst);
                main.postDelayed(()->retry(c),burst,450);
            }catch(IOException e){
                prefs(c).edit().putBoolean("storageError",true).apply();
            }finally{if(tmp!=null)tmp.delete();}
        });
    }

    // Schedule before attempting the immediate transfer. A lost ACK or process
    // death leaves the file and a persisted, Wi-Fi-constrained retry.
    private static void schedule(Context c){
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(js.getPendingJob(RETRY)!=null)return;
        NetworkRequest wifi=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
        JobInfo job=new JobInfo.Builder(RETRY,new ComponentName(c,PressureSync.class))
            .setPersisted(true).setRequiredNetwork(PhoneHost.LOCAL?null:wifi).setMinimumLatency(30000)
            .setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        try{
            if(js.schedule(job)!=JobScheduler.RESULT_SUCCESS)throw new IllegalStateException();
        }catch(IllegalStateException e){
            main.postDelayed(()->retry(c),60000);
        }
    }

    static synchronized void retry(Context context){
        Context c=context.getApplicationContext();
        if(!hasPending(c)||!PhoneHost.LOCAL&&!c.getSharedPreferences("mac",0).contains("token"))return;
        schedule(c);
        if(queued)return;
        queued=true;
        sender.execute(()->{
            synchronized(PressureSync.class){queued=false;}
            drain(c);
        });
    }

    private static boolean drain(Context c){
        File[] batch=batch(c);
        MeterStore store=MeterStore.get(c);
        List<MeterStore.Item> meter=store.rows(false,-1);
        var weights=ScaleStore.get(c).outbox();
        int firstWeight=batch.length+meter.size();
        int total=firstWeight+weights.size();
        SyncDestination.active(c).deliver(total,new SyncDestination.Outbox(){
            public byte[] read(int i)throws IOException{
                if(i<batch.length)return Files.readAllBytes(batch[i].toPath());
                if(i<firstWeight)return meter.get(i-batch.length).payload();
                return weights.get(i-firstWeight).payload();
            }
            public void acknowledge(int i)throws IOException{
                if(i>=firstWeight){
                    ScaleStore.get(c).acknowledge(weights.get(i-firstWeight));
                }else if(i>=batch.length){
                    store.acknowledge(meter.get(i-batch.length));
                }else{
                    File file=batch[i];
                    if(AirStore.owns(c,file)){
                        AirStore.ack(c,file);
                    }else if(MealQueue.owns(c,file)){
                        MealQueue.acknowledge(c,file);
                    }else if(BreathSync.owns(c,file)||GymStore.dir(c).equals(file.getParentFile())){
                        Files.delete(file.toPath());
                    }else if(GlucoseSync.owns(c,file)){
                        GlucoseSync.acknowledge(c,file);
                    }else{
                        if(PhoneHost.LOCAL && root(c).equals(file.getParentFile())){
                            // The phone has durably accepted this precise record. A failed
                            // watch prompt must never make the pressure upload fail.
                            try{
                                var record=new org.json.JSONObject(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
                                CuffSession.committed(c,record);
                                if(Boolean.TRUE.equals(record.opt("irregular")))
                                    WatchControl.cuff(c,record.getLong("at"));
                            }catch(Exception ignored){}
                        }
                        Files.delete(file.toPath());
                        prefs(c).edit().putLong("delivered",System.currentTimeMillis()).apply();
                    }
                }
            }
        });
        boolean remaining=hasPending(c);
        if(!remaining){
            delay=30000;
            main.removeCallbacksAndMessages(fastRetry);
        }else if(quick==null||!main.hasCallbacks(quick)){
            if(quick==null)quick=()->retry(c);
            main.postDelayed(quick,fastRetry,delay);
            delay=Math.min(900000,2*delay);
        }
        return remaining;
    }
    // Handler retries do not wake a sleeping Pixel. The persisted job handles
    // process death and OS suspension. Never hold an Activity reference here.
    private static Runnable quick;
    private JobParameters running;
    @Override public boolean onStartJob(JobParameters params){
        running=params;
        sender.execute(()->{
            boolean remaining=drain(getApplicationContext());
            main.post(()->{
                if(running!=params)return;
                running=null;
                jobFinished(params,remaining||hasPending(this));
            });
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){running=null;return true;}
}
