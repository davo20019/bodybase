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

/** Persisted Wi-Fi job for pressure, glucose, weight, breathing checks meal photos and CPAP samples. Retain the original service name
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
        File[] sugar=GlucoseSync.pending(c),cuff=pending(c);
        File[] checks=BreathSync.pending(c),meals=MealQueue.pending(c),air=AirStore.pending(c);
        File[] all=Arrays.copyOf(sugar,sugar.length+cuff.length+checks.length+meals.length+air.length);
        System.arraycopy(air,0,all,sugar.length+cuff.length+checks.length,air.length);
        System.arraycopy(meals,0,all,all.length-meals.length,meals.length);
        System.arraycopy(checks,0,all,sugar.length+cuff.length,checks.length);
        System.arraycopy(cuff,0,all,sugar.length,cuff.length);
        return all;
    }
    private static boolean hasPending(Context c){return AirStore.pending(c).length>0||MealQueue.pending(c).length>0||BreathSync.pending(c).length>0||count(c)>0||GlucoseSync.pending(c).length>0||MeterStore.get(c).pending()>0||ScaleStore.get(c).pending()>0;}

    static void receive(Context context, Pressure reading){
        Context c=context.getApplicationContext();
        writer.execute(()->{
            File dir=root(c);
            File tmp=null;
            try{
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                tmp=File.createTempFile("cuff-", ".tmp",dir);
                try(FileOutputStream stream=new FileOutputStream(tmp)){
                    stream.write(reading.json().getBytes(StandardCharsets.UTF_8));
                    stream.getFD().sync();
                }
                Files.move(tmp.toPath(),new File(dir,UUID.randomUUID()+".json").toPath(),
                    StandardCopyOption.ATOMIC_MOVE);
                prefs(c).edit().putBoolean("storageError",false).apply();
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
            .setPersisted(true).setRequiredNetwork(wifi).setMinimumLatency(30000)
            .setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        try{
            if(js.schedule(job)!=JobScheduler.RESULT_SUCCESS)throw new IllegalStateException();
        }catch(IllegalStateException e){
            main.postDelayed(()->retry(c),60000);
        }
    }

    static synchronized void retry(Context context){
        Context c=context.getApplicationContext();
        if(!hasPending(c)||!c.getSharedPreferences("mac",0).contains("token"))return;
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
        // Reuse the authenticated session for a burst. The receiver acknowledges
        // each file separately and closes on a rejected row. Skip that file for
        // this pass only so an at-collision never prevents later deliveries.
        int[] index={0};
        while(index[0]<total){
            int before=index[0];
            try{
                Push.connected(c,(socket,out)->{
                    while(index[0]<total){
                        int i=index[0];
                        File file=i<batch.length?batch[i]:null;
                        var weight=i>=firstWeight?weights.get(i-firstWeight):null;
                        MeterStore.Item item=file==null&&weight==null?meter.get(i-batch.length):null;
                        byte[] body=weight!=null?weight.payload():file==null?item.payload():Files.readAllBytes(file.toPath());
                        out.write(body);out.write(10);out.flush();
                        index[0]++;
                        if(socket.getInputStream().read()!=2)throw new EOFException();
                        if(weight!=null){
                            ScaleStore.get(c).acknowledge(weight);
                        }else if(file==null){
                            store.acknowledge(item);
                        }else if(AirStore.owns(c,file)){
                            AirStore.ack(c,file);
                        }else if(MealQueue.owns(c,file)){
                            MealQueue.acknowledge(c,file);
                        }else if(BreathSync.owns(c,file)){
                            Files.delete(file.toPath());
                        }else if(GlucoseSync.owns(c,file)){
                            GlucoseSync.acknowledge(c,file);
                        }else{
                            Files.delete(file.toPath());
                            prefs(c).edit().putLong("delivered",System.currentTimeMillis()).apply();
                        }
                    }
                });
            }catch(Exception e){
                if(index[0]==before||!(e instanceof EOFException))break;
            }
        }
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
