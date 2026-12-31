package dev.loor.pulse;

import android.os.*;
import com.samsung.android.service.health.tracking.*;
import com.samsung.android.service.health.tracking.data.*;
import java.util.*;

/** One SDK connection, independent channels and bounded flush at shutdown. */
final class NightBeats {
    private final android.content.Context owner;
    private final BeatSink sink;
    private final NightStats stats;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private HealthTrackingService service;
    private int generation,failures;
    private boolean closed,connected,ending;
    private long last=-1,lastSkin=-1,lastPpg=-1,cutoff=Long.MAX_VALUE;
    private Runnable drained;
    int good,seen,errors,skinGood,skinSeen,skinErrors,ppgSeen,ppgGood,ppgErrors;
    private final Channel heart=new Channel(HealthTrackerType.HEART_RATE_CONTINUOUS),
        skin=new Channel(HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS),
        optical=new Channel(HealthTrackerType.PPG_CONTINUOUS);
    void startOptical(){
        optical.enabled=true;
        optical.listen();
    }
    NightBeats(android.content.Context owner,BeatSink sink,boolean intervals,boolean temperature){
        stats=owner instanceof PulseService service?service.stats:null;
        this.owner=owner;this.sink=sink;heart.enabled=intervals;skin.enabled=temperature;
    }
    private final class Channel {
        final HealthTrackerType type;
        final boolean temperature;
        HealthTracker tracker;
        boolean enabled,waiting;
        int serial,attempts;
        long received;
        Channel(HealthTrackerType t){type=t;temperature=t==HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS;}
        void error(){if(this==optical)ppgErrors++;else if(temperature)skinErrors++;else errors++;}
        void release(){
            serial++;
            if(tracker!=null)try{tracker.unsetEventListener();}catch(RuntimeException ignored){}
            tracker=null;waiting=false;
        }
        void fail(int key){
            if(key!=serial||closed||ending)return;
            error();
            release();
            int token=serial;
            ui.postDelayed(()->{if(token==serial)listen();},Math.min(300000L,15000L<<Math.min(5,attempts++)));
        }
        void listen(){
            if(!enabled||closed||ending||!connected||tracker!=null)return;
            int key=++serial;
            try{
                if(!service.getTrackingCapability().getSupportHealthTrackerTypes().contains(type)){
                    error();
                    return;
                }
                tracker=this==optical?service.getHealthTracker(type,EnumSet.of(PpgType.GREEN)):service.getHealthTracker(type);
                received=SystemClock.elapsedRealtime();
                tracker.setEventListener(new HealthTracker.TrackerEventListener(){
                    public void onFlushCompleted(){
                        ui.postDelayed(()->{
                            if(key==serial&&ending){waiting=false;finishDrain(false);}
                        },200);
                    }
                    public void onError(HealthTracker.TrackerError e){ui.post(()->fail(key));}
                    public void onDataReceived(List<DataPoint> points){
                        if(points==null||points.isEmpty())return;
                        var copy=new ArrayList<>(points);
                        ui.post(()->{
                            if(key!=serial||closed)return;
                            if(stats!=null)stats.sdkBatch(copy.size());
                            received=SystemClock.elapsedRealtime();attempts=0;
                            if(type==HealthTrackerType.PPG_CONTINUOUS)acceptPpg(copy);else if(temperature)acceptSkin(copy);else accept(copy);
                        });
                    }
                });
            }catch(RuntimeException|LinkageError e){fail(key);}
        }
        boolean flush(){
            try{return tracker!=null&&tracker.flush();}catch(RuntimeException e){return false;}
        }
        void check(){
            if(tracker==null||ending)return;
            // Let the platform deliver its normal batches. Preserve the existing
            // silence limits and always drain both channels on a normal stop.
            if(stats!=null){
                if(!NightBatch.watchdogDue(temperature,SystemClock.elapsedRealtime()-received))return;
                stats.sdkFlush();
            }
            flush();
            int key=serial;
            ui.postDelayed(()->{
                if(serial==key&&SystemClock.elapsedRealtime()-received>(temperature?1200000L:600000L))fail(key);
            },10000);
        }
    }
    private final Runnable check=new Runnable(){
        public void run(){
            if(closed||ending)return;
            heart.check();skin.check();optical.check();
            ui.postDelayed(this,stats==null?300000:60000);
        }
    };
    void end(long until,Runnable complete){
        ending=true;cutoff=until;drained=complete;
        // An unavailable channel or rejected flush cannot confirm delivery.
        // For batched nights let Recording's full deadline handle that case.
        for(Channel c:new Channel[]{heart,skin,optical}){
            c.waiting=c.flush() || (stats!=null && c.enabled);
        }
        if(!heart.waiting&&!skin.waiting&&!optical.waiting)finishDrain(true);
        else if(stats==null)ui.postDelayed(()->finishDrain(true),3000);
    }
    private void finishDrain(boolean force){
        if(!force&&(heart.waiting||skin.waiting||optical.waiting))return;
        Runnable r=drained;drained=null;
        if(r!=null)r.run();
    }
    private void release(){
        generation++;connected=false;heart.release();skin.release();optical.release();
        ui.removeCallbacks(check);
        if(service!=null)try{service.disconnectService();}catch(RuntimeException ignored){}
        service=null;
    }
    void stop(){closed=true;release();ui.removeCallbacksAndMessages(null);}
    private void failed(int key){
        if(key!=generation||closed||ending)return;
        release();errors++;
        ui.postDelayed(this::connect,Math.min(300000L,15000L<<Math.min(5,failures++)));
    }
    void connect(){
        if(closed||ending)return;
        int key=++generation;
        try{
            service=new HealthTrackingService(new ConnectionListener(){
                public void onConnectionSuccess(){ui.post(()->{
                    if(key!=generation||closed||ending||connected)return;
                    connected=true;failures=0;heart.listen();skin.listen();optical.listen();ui.postDelayed(check,300000);
                });}
                public void onConnectionFailed(HealthTrackerException e){ui.post(()->failed(key));}
                public void onConnectionEnded(){ui.post(()->failed(key));}
            },owner);
            service.connectService();
            ui.postDelayed(()->{if(!connected)failed(key);},12000);
        }catch(RuntimeException|LinkageError e){failed(key);}
    }
    private void acceptPpg(List<DataPoint> points){
        for(DataPoint p:points)try{
            long t=p.getTimestamp();
            if(t<=lastPpg||t>cutoff||t>System.currentTimeMillis()+1000)continue;
            Integer status=p.getValue(ValueKey.PpgSet.GREEN_STATUS);
            Integer green=p.getValue(ValueKey.PpgSet.PPG_GREEN);
            if(sink.optical(t,status==null?-999:status,green)){
                lastPpg=t;ppgSeen++;
                if(status!=null&&status==0&&green!=null)ppgGood++;
            }
        }catch(RuntimeException ignored){ppgErrors++;}
    }
    private void acceptSkin(List<DataPoint> points){
        for(DataPoint p:points)try{
            long t=p.getTimestamp();
            if(t<=lastSkin||t>cutoff||t>System.currentTimeMillis()+1000)continue;
            Integer status=p.getValue(ValueKey.SkinTemperatureSet.STATUS);
            Float wrist=p.getValue(ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE);
            Float ambient=p.getValue(ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE);
            if(sink.skin(t,status==null?-999:status,wrist==null?Float.NaN:wrist,ambient==null?Float.NaN:ambient)){
                lastSkin=t;skinSeen++;
                if(status!=null&&status==0&&wrist!=null&&Float.isFinite(wrist))skinGood++;
            }
        }catch(RuntimeException ignored){skinErrors++;}
    }
    private void accept(List<DataPoint> points){
        long batchEnd=points.get(points.size()-1).getTimestamp();
        // A batched delivery aggregates IBIs on its first report. If each report
        // carries its own list, preserve those individual reporting times.
        boolean grouped=points.size()>1;
        for(int i=1;grouped && i<points.size();i++){
            try{
                List<Integer> later=points.get(i).getValue(ValueKey.HeartRateSet.IBI_LIST);
                if(later!=null && !later.isEmpty())grouped=false;
            }catch(RuntimeException ignored){break;}
        }
        for(DataPoint p:points)try{
            long t=p.getTimestamp();
            if(t<=last||t>cutoff||t>System.currentTimeMillis()+1000)continue;
            Integer status=p.getValue(ValueKey.HeartRateSet.HEART_RATE_STATUS);
            Integer bpm=p.getValue(ValueKey.HeartRateSet.HEART_RATE);
            List<Integer> ibi=p.getValue(ValueKey.HeartRateSet.IBI_LIST);
            List<Integer> flags=p.getValue(ValueKey.HeartRateSet.IBI_STATUS_LIST);
            int n=ibi==null?0:ibi.size(),valid=0;
            StringBuilder line=new StringBuilder().append(status==null?-999:status).append(' ')
                .append(bpm==null?0:bpm).append(' ').append(n);
            for(int i=0;i<n;i++){
                Integer v=ibi.get(i);
                Integer q=flags==null||flags.size()!=n?null:flags.get(i);
                // Separate missing/misaligned metadata from Samsung's explicit -1 error.
                int ms=v==null?0:v,flag=q==null?-999:q;
                line.append(' ').append(ms).append(' ').append(flag);
                if(status!=null&&status==1&&flag==0&&ms>0)valid++;
            }
            // The first report in a Samsung batch can contain every IBI pair.
            if(n>0&&(grouped||n>4)&&batchEnd>t)sink.batch(t,Math.min(batchEnd,cutoff));
            if(sink.beat(t,line)){last=t;good+=valid;seen+=n;}
        }catch(RuntimeException ignored){errors++;}
    }
}
