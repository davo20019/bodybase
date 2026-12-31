package dev.loor.night;

import android.app.job.*;
import android.content.*;
import android.net.*;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Deliver independent copies only after local commit. Never route local reads via this queue. */
public final class Mirror extends JobService {
    private static final int JOB=8520;
    private static final ExecutorService sender=Executors.newSingleThreadExecutor();
    private static final Set<String> TYPES=Set.of("glucose-v1","glucose-v2","pressure-v1","weight-v1","portable-workout-v1");
    private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"desktop-copy");}
    private static SharedPreferences prefs(Context c){return Push.peer(c);}
    static File[] pending(Context c){
        File[] all=dir(c).listFiles((d,n)->n.endsWith(".json"));
        if(all==null)return new File[0];
        Arrays.sort(all);
        return all;
    }
    static synchronized void queue(Context c,String json)throws Exception{
        if(!HomeDevices.paired(c))return;
        JSONObject record=new JSONObject(json);
        String kind=record.optString("kind");
        if(kind.equals("pressure-v1")&&record.has("context")){
            // Investigation metadata stays local. Older collectors require exactly pressure-v1.
            record.remove("context");
            json=record.toString();
        }else if(kind.equals("scale-v1")){
            // The owner elected to copy weight. Do not forward raw scale frames.
            json=new JSONObject().put("kind","weight-v1").put("at",record.getLong("at"))
                .put("kg",record.getDouble("kg")).put("source",record.getString("source")).toString();
        }else if(!TYPES.contains(kind))return;
        byte[] data=json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String id=Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(data));
        File folder=dir(c);
        Files.createDirectories(folder.toPath());
        File tmp=File.createTempFile("out-",".tmp",folder);
        try{
            try(FileOutputStream stream=new FileOutputStream(tmp)){
                stream.write(data);stream.getFD().sync();
            }
            Files.move(tmp.toPath(),new File(folder,id+".json").toPath(),StandardCopyOption.ATOMIC_MOVE);
        }finally{tmp.delete();}
        schedule(c);
    }
    static void schedule(Context c){
        if(!HomeDevices.paired(c)||pending(c).length==0)return;
        var js=c.getSystemService(JobScheduler.class);
        if(js.getPendingJob(JOB)!=null)return;
        js.schedule(new JobInfo.Builder(JOB,new ComponentName(c,Mirror.class))
            .setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
            .setPersisted(true).setMinimumLatency(1000).build());
    }
    static void detach(Context c,java.util.function.Consumer<Boolean> done){
        Context app=c.getApplicationContext();
        sender.execute(()->{
            synchronized(Mirror.class){
                try{
                    // Copies can only enter this queue after the local commit. Never remove the source.
                    for(File pending:pending(app))Files.deleteIfExists(pending.toPath());
                    if(!prefs(app).edit().clear().commit())throw new IOException();
                    app.getSystemService(JobScheduler.class).cancel(JOB);
                    done.accept(true);
                }catch(IOException e){done.accept(false);}
            }
        });
    }
    static void retry(Context c){
        Context app=c.getApplicationContext();
        sender.execute(()->{deliver(app);schedule(app);});
    }
    static void deliver(Context c){
        if(!HomeDevices.paired(c))return;
        File[] batch=pending(c);
        SyncDestination.pairedMac(c).deliver(batch.length,new SyncDestination.Outbox(){
            public byte[] read(int i)throws IOException{
                String record=new String(Files.readAllBytes(batch[i].toPath()),java.nio.charset.StandardCharsets.UTF_8);
                return ("{\"desktop_copy\":\"v1\",\"record\":"+record+"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            public void acknowledge(int i)throws IOException{
                if(!prefs(c).edit().putLong("synced",System.currentTimeMillis()).commit())throw new IOException();
                Files.deleteIfExists(batch[i].toPath());
            }
        });
    }
    public boolean onStartJob(JobParameters params){
        sender.execute(()->{
            deliver(this);
            jobFinished(params,pending(this).length>0);
        });
        return true;
    }
    public boolean onStopJob(JobParameters params){return true;}
}
