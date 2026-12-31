package dev.loor.night;

import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Bounded memory only. A slow Mac must never stall microphone capture or score delivery. */
final class ReplayUpload implements ClipBuffer.Sink {
    private final Context context;
    private final String id;
    private final int days;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,15,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(8),r->new Thread(r,"Replay Wi-Fi"));
    private volatile int sent;
    private final java.util.concurrent.atomic.AtomicInteger dropped=new java.util.concurrent.atomic.AtomicInteger();
    private volatile boolean offline;
    ReplayUpload(Context c,String id,int days){context=c.getApplicationContext();this.id=id;this.days=days;}
    String status(){
        int pending=worker.getQueue().size()+worker.getActiveCount();
        return "Audio · "+sent+" batches saved"+(pending>0?" · "+pending+" pending":"")
            +(offline&&pending>0?(PhoneHost.LOCAL?" · check storage":" · check Wi-Fi"):"")+(dropped.get()>0?" · "+dropped.get()+" lost":"");
    }
    public void send(long at,byte[] pcm){
        try{worker.execute(()->{
            long end=SystemClock.elapsedRealtime()+45000;
            try{
                byte[] data=new JSONObject().put("kind","audio-v1").put("id",id).put("at",at)
                    .put("days",days).put("pcm",Base64.encodeToString(pcm,Base64.NO_WRAP))
                    .toString().getBytes(StandardCharsets.US_ASCII);
                do{
                    try{Push.sendPreview(context,data);sent++;offline=false;return;}
                    catch(Exception ex){offline=true;Thread.sleep(3500);}
                }while(SystemClock.elapsedRealtime()<end);
            }catch(Exception ignored){}
            dropped.incrementAndGet();
        });}catch(RejectedExecutionException full){dropped.incrementAndGet();}
    }
    void finish(){
        worker.shutdown();
        try{if(worker.awaitTermination(18,TimeUnit.SECONDS))return;}
        catch(InterruptedException ex){Thread.currentThread().interrupt();}
        dropped.addAndGet(worker.shutdownNow().size());
    }
}
