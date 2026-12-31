package dev.loor.pulse;

import android.content.Context;
import android.hardware.*;
import android.os.*;
import android.view.Display;
import android.hardware.display.DisplayManager;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Session-relative time comes from SensorEvent.timestamp, including device sleep.
 * Keep unmodified values, quality, sensor identities and a wall clock anchor. */
final class Recording implements BeatSink, SensorEventListener2, DisplayManager.DisplayListener {
    final String session = UUID.randomUUID().toString();
    private final long epoch = System.currentTimeMillis(), origin = SystemClock.elapsedRealtimeNanos();
    private final PulseService owner;
    private final SensorManager manager;
    private final File spool;
    private final JSONObject meta = new JSONObject();
    private final Map<Sensor,Integer> streams = new IdentityHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Display display;
    private int sequence, count;
    private int[] rowsBySensor;
    private void counted(int index){
        count++;
        if(rowsBySensor!=null)rowsBySensor[index]++;
    }
    private boolean closed;
    private long lastFlush;
    private Sensor raw;
    private boolean nightMode;
    boolean monitorMorning;
    final NightMotion motion=new NightMotion();
    SideReminder cues;
    NightBeats beats;
    private int beatIndex,skinIndex;
    long elapsedMs(){return (SystemClock.elapsedRealtimeNanos()-origin)/1000000L;}
    private int opticalIndex=-1;
    public boolean optical(long stamp,int status,Integer green){
        if(closed||opticalIndex<0||stamp<epoch)return false;
        data.append((stamp-epoch)*1000000L).append(' ').append(opticalIndex).append(' ').append(status)
            .append(' ');
        if(green==null)data.append("NaN");else data.append(green.intValue());
        data.append('\n');
        counted(opticalIndex);
        if(full())flush();
        return true;
    }
    void trialWindow(int phase,long duration,int from,int to,int pulses){
        data.append(SystemClock.elapsedRealtimeNanos()-origin).append(" -5 ").append(phase)
            .append(' ').append(duration).append(' ').append(from).append(' ').append(to)
            .append(' ').append(pulses).append('\n');
    }
    public boolean skin(long stamp,int status,float wrist,float ambient){
        if(closed||stamp<epoch)return false;
        data.append((stamp-epoch)*1000000L).append(' ').append(skinIndex).append(' ').append(status)
            .append(' ').append(wrist).append(' ').append(ambient).append('\n');
        counted(skinIndex);
        if(full())flush();
        return true;
    }
    public void batch(long first,long last){
        if(!closed && first>=epoch && last>=first && last<=System.currentTimeMillis()+1000)
            data.append((first-epoch)*1000000L).append(" -4 0 ").append(last-epoch).append('\n');
    }
    public boolean beat(long stamp,StringBuilder row){
        if(closed||stamp<epoch)return false;
        data.append((stamp-epoch)*1000000L).append(' ').append(beatIndex).append(' ').append(row).append('\n');
        counted(beatIndex);
        if(full())flush();
        return true;
    }
    boolean hasRaw(){return raw!=null;}
    static final int[] NIGHT_TYPES={Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_LIGHT,Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT};
    private StringBuilder data = new StringBuilder(32000);
    private static final ExecutorService disk = WatchApp.disk;
    static final int LIMIT = 384*1024*1024;
    private static final int[] TYPES = {
        Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD,
        Sensor.TYPE_GYROSCOPE_UNCALIBRATED, Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED,
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, Sensor.TYPE_PRESSURE, Sensor.TYPE_LIGHT,
        Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION,
        Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
        Sensor.TYPE_STEP_COUNTER, Sensor.TYPE_STEP_DETECTOR, Sensor.TYPE_HEART_BEAT,
        Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_RELATIVE_HUMIDITY
    };

    Recording(PulseService owner, SensorManager manager) {
        this.owner = owner;
        this.manager = manager;
        spool = owner.getDir("outbox",Context.MODE_PRIVATE);
        display = owner.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
    }

    private Sensor heart,clock;
    private NightBatch batch;
    private NightBlock block;
    private NightStats stats;
    private NightBatch.Drain drain;
    private final NightBatch.RawTail rawTail=new NightBatch.RawTail();
    private Runnable drained;
    private int writes;
    private boolean watchingDisplay,defaultHeartWakes;
    private int lastDisplay=-1;

    // Never substitute a vendor stream. For standard Android sensors, require
    // a matching wake-up implementation before changing any registrations.
    private Sensor wakeVariant(Sensor s){
        if(s.isWakeUpSensor())return s;
        if(s.getType()>=Sensor.TYPE_DEVICE_PRIVATE_BASE || "com.samsung.sensor.hr_raw".equals(s.getStringType()))return null;
        Sensor w=manager.getDefaultSensor(s.getType(),true);
        return w!=null && w.isWakeUpSensor() && w.getType()==s.getType()
            && w.getStringType().equals(s.getStringType()) && w.getVendor().equals(s.getVendor())
            && w.getVersion()==s.getVersion() && w.getReportingMode()==s.getReportingMode()
            && w.getResolution()==s.getResolution() && w.getMaximumRange()==s.getMaximumRange()
            && w.getMinDelay()==s.getMinDelay() && w.getMaxDelay()==s.getMaxDelay()?w:null;
    }
    private List<Sensor> wakeSet(List<Sensor> defaults){
        List<Sensor> result=new ArrayList<>();
        for(Sensor s:defaults){
            Sensor w=wakeVariant(s);
            if(w==null || !NightBatch.supported(w.isWakeUpSensor(),w.getFifoMaxEventCount(),
                    w.getReportingMode()==Sensor.REPORTING_MODE_ON_CHANGE) || result.contains(w))return null;
            result.add(w);
        }
        return result;
    }
    private boolean register(Sensor sensor,int period,int latency){
        try{return manager.registerListener(this,sensor,period,latency);}
        catch(SecurityException | IllegalArgumentException ignored){return false;}
    }

    boolean start(Sensor pulse, boolean night,boolean optimize) {
        nightMode=night;
        if(night&&optimize)cues=SideReminder.start(owner,origin/1000000L);
        try {
            meta.put("session",session).put("epoch_ms",epoch).put("origin_ns",origin)
                .put("mode",night ? "night":"workout").put("format",1);
            JSONArray sensors = new JSONArray();
            meta.put("sensors",sensors);
            List<Sensor> selected = new ArrayList<>();
            selected.add(pulse);
            for (int type : night ? NIGHT_TYPES : TYPES) {
                Sensor s = manager.getDefaultSensor(type);
                if (s != null && !selected.contains(s)) selected.add(s);
            }
            boolean validation=owner.trial!=null&&owner.trial.validation;
            if(!validation&&(!night || owner.getSharedPreferences("night",0).getBoolean("raw",true))){
                for (Sensor s : manager.getSensorList(Sensor.TYPE_ALL)) {
                    if ("com.samsung.sensor.hr_raw".equals(s.getStringType())) selected.add(s);
                }
            }
            var config=owner.getSharedPreferences("night",0);
            // Only an explicit Record day session uses day intervals. All-day pulse stays low power.
            boolean intervals=BuildConfig.HAS_SAMSUNG&&!validation&&(night||owner.trial==null)
                &&config.getBoolean(night?"ibi":"day_ibi",false);
            boolean temperature=BuildConfig.HAS_SAMSUNG&&night&&!validation&&config.getBoolean("skin",false)&&NightSchedule.allowed(owner,NightSchedule.SKIN);
            List<Sensor> wake=null;
            if(optimize){
                batch=new NightBatch();
                block=new NightBlock();
                stats=owner.stats;
                if(intervals || temperature)stats.sdkGuard();
                defaultHeartWakes=pulse.isWakeUpSensor();
                if(!intervals && !temperature){
                    try{wake=wakeSet(selected);}catch(RuntimeException ignored){ /* Use original sensors. */ }
                }
                if(wake==null)batch.requireAwake();
                try{
                    owner.getSystemService(DisplayManager.class).registerDisplayListener(this,main);
                    watchingDisplay=true;
                }catch(RuntimeException ignored){batch.requireAwake();}
            }
            for(int i=0;i<selected.size();i++){
                Sensor original=selected.get(i);
                Sensor sensor=wake==null?original:wake.get(i);
                int period = switch(sensor.getType()) {
                    case Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
                         Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> night ? 100000 : 40000;
                    case Sensor.TYPE_LIGHT, Sensor.TYPE_PRESSURE -> 1000000;
                    default -> night ? 500000 : 200000;
                };
                boolean isHeart=original==pulse;
                if(isHeart)period=SensorManager.SENSOR_DELAY_NORMAL;
                boolean motion=sensor.getType()==Sensor.TYPE_ACCELEROMETER;
                int latency=night?NightBatch.NORMAL_US:500000;
                if(optimize && isHeart)latency=sensor.getFifoMaxEventCount()>0?NightBatch.SHORT_US:0;
                if(wake!=null && motion)latency=NightBatch.SHORT_US;
                if(optimize && sensor.getFifoMaxEventCount()==0)latency=0;
                // In other modes the service owns the immediate heart listener.
                boolean ok=(isHeart && !optimize) || register(sensor,period,latency);
                if(!ok && optimize){
                    batch.requireAwake();
                    sensor=original;
                    latency=isHeart?0:NightBatch.NORMAL_US;
                    ok=register(original,period,latency);
                    if(!ok && !isHeart){
                        latency=0;
                        ok=register(original,period,latency);
                    }
                }
                if(isHeart && !ok){
                    // Heart is always first. No other streams have started yet.
                    if(watchingDisplay)owner.getSystemService(DisplayManager.class).unregisterDisplayListener(this);
                    return false;
                }
                if(optimize){
                    if(isHeart)heart=sensor;
                    if(motion && wake!=null && ok && sensor.getReportingMode()==Sensor.REPORTING_MODE_CONTINUOUS)
                        clock=sensor;
                    boolean buffered=latency>0 && sensor.getFifoMaxEventCount()>0;
                    stats.sensor(sensor.isWakeUpSensor(),buffered);
                    batch.registered(ok && sensor.isWakeUpSensor(),buffered ||
                        sensor.getReportingMode()==Sensor.REPORTING_MODE_ON_CHANGE,sensor==clock);
                }
                if (ok) {
                    streams.put(sensor,sensors.length());
                    if ("com.samsung.sensor.hr_raw".equals(sensor.getStringType())) raw=sensor;
                }
                JSONObject descriptor=new JSONObject().put("name",sensor.getName()).put("type",sensor.getStringType())
                    .put("id",sensor.getType()).put("registered",ok).put("requested_us",isHeart?200000:period);
                if(optimize)descriptor.put("wake_up",sensor.isWakeUpSensor())
                    .put("fifo_reserved",sensor.getFifoReservedEventCount())
                    .put("fifo_max",sensor.getFifoMaxEventCount()).put("requested_latency_us",latency);
                sensors.put(descriptor);
            }
            if(intervals){
                beatIndex=sensors.length();
                sensors.put(new JSONObject().put("name","Samsung heart intervals · ms and quality")
                    .put("type","samsung.sdk.heart").put("id",91000).put("requested",true));
            }
            if(temperature){
                skinIndex=sensors.length();
                sensors.put(new JSONObject().put("name","Samsung wrist and ambient temperature · °C")
                    .put("type","samsung.sdk.skin").put("id",91001).put("requested",true));
            }
            if(owner.trial!=null){
                meta.put("benchmark","green-ppg-v1");
                if(validation){
                    meta.put("breathStartMs",BreathClock.READY);
                    if(owner.remoteId!=null)meta.put("breathId",owner.remoteId);
                }
                opticalIndex=sensors.length();
                sensors.put(new JSONObject().put("name","Samsung green PPG · raw counts")
                    .put("type","samsung.sdk.ppg.green").put("id",91004).put("requested_us",40000));
            }
            if(batch!=null)rowsBySensor=new int[sensors.length()];
            if(intervals||temperature||owner.trial!=null){
                beats=new NightBeats(owner,this,intervals,temperature);
                if(validation)beats.startOptical();
                beats.connect();
            }
        } catch (JSONException e) { throw new IllegalStateException(e); }
        lastFlush = PulseService.now();
        return true;
    }

    boolean idleDisplay(){return watchingDisplay && lastDisplay==Display.STATE_OFF;}
    boolean suspendEligible(){
        return batch!=null && batch.eligible() && (DayPulseService.active==null || defaultHeartWakes);
    }
    boolean canSuspend(long now,boolean idle){
        // All-day pulse can start independently and uses the default heart
        // sensor, even when Night has a separate wake-up variant.
        return batch!=null && batch.maySleep(now,idle && writes==0) && suspendEligible();
    }
    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {
        if(sensor==heart && !closed && drain==null)owner.onAccuracyChanged(sensor,accuracy);
    }
    @Override public void onSensorChanged(SensorEvent e) {
        if (closed) return;
        if(drain!=null && !drain.accepts(e.timestamp)){
            if(e.sensor==raw)rawTail.after(e.timestamp);
            return;
        }
        Integer index = streams.get(e.sensor);
        if (index == null) return;
        if(batch!=null && e.sensor==raw)rawTail.before(e.timestamp);
        if(nightMode&&e.sensor.getType()==Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT){
            motion.worn=(int)e.values[0];
            if(cues!=null&&motion.worn!=1)cues.reset();
        }
        if(cues!=null&&drain==null&&!owner.closing&&e.sensor.getType()==Sensor.TYPE_ACCELEROMETER)
            cues.add(e.timestamp/1000000L,e.values,motion,display);
        if(monitorMorning&&e.sensor.getType()==Sensor.TYPE_ACCELEROMETER)
            motion.motion(e.timestamp/1000000,e.values[0],e.values[1],e.values[2],true);
        if(block==null || !block.append(data,e.timestamp-origin,index,e.accuracy,e.values)){
            data.append(e.timestamp-origin).append(' ').append(index).append(' ').append(e.accuracy);
            SensorRows.append(data,e.values);
        }
        if(stats!=null)stats.delivery(PulseService.now());
        counted(index);
        if (full()) flush();
        if(drain!=null)return;
        if(e.sensor==heart)owner.updatePulse(e);
        if(e.sensor==clock){
            long now=PulseService.now();
            batch.motionDelivered(now);
            owner.motionWake(now);
        }
    }

    // Published by the existing disk writer. No extra directory walks on the sensor thread.
    volatile boolean storagePressure;
    // Owned by the single disk writer. Acknowledgements can only reduce
    // this estimate. Recheck periodically and on every write near the limit.
    private long queuedBytes;
    private long nextBattery;
    private void battery(){
        if(!nightMode)return;
        BatteryManager b=owner.getSystemService(BatteryManager.class);
        int level=b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        boolean charging=b.isCharging();
        data.append(SystemClock.elapsedRealtimeNanos()-origin).append(" -3 0 ")
            .append(level).append(' ')
            .append(b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)).append(' ')
            .append(charging?1:0).append(' ').append(owner.wifi==null?0:1).append('\n');
        owner.nightBattery(level,charging);
    }
    void tick(long now) {
        if(now>=nextBattery){battery();nextBattery=now+60000;}
        displaySample(display.getState());
        if (now - lastFlush >= (nightMode ? 60000 : sequence==0 ? 4000 : 10000)) flush();
    }
    // Keep real screen transitions between idle ticks, including short wakes.
    private void displaySample(int state){
        lastDisplay=state;
        data.append(SystemClock.elapsedRealtimeNanos()-origin).append(" -1 0 ")
            .append(state).append(' ').append(count).append('\n');
    }
    @Override public void onDisplayAdded(int id){}
    @Override public void onDisplayRemoved(int id){}
    @Override public void onDisplayChanged(int id){
        if(id!=Display.DEFAULT_DISPLAY || closed || drain!=null)return;
        int state=display.getState();
        if(cues!=null&&state==Display.STATE_ON)cues.reset();
        if(state!=lastDisplay)displaySample(state);
    }
    void checkpoint(Runnable written){
        flush();
        disk.execute(()->main.post(written));
    }
    private boolean full(){
        return data.length()>=400000 || (block!=null && block.full(data.length()));
    }
    private void flush() {
        if (data.length()==0) return;
        lastFlush=PulseService.now();
        StringBuilder rows = data;
        NightBlock part=block;
        if(part!=null)block=new NightBlock();
        data = new StringBuilder(32000);
        int seq = sequence++;
        String header;
        try { header = meta.put("part",seq).put("final",closed).toString(); }
        catch (JSONException e) { throw new IllegalStateException(e); }
        if(batch!=null){writes++;owner.keepAwake();}
        disk.execute(() -> {
            try {
                if(part==null || seq%15==0 || storagePressure || queuedBytes>=LIMIT*3/4){
                    File[] queued=spool.listFiles();
                    if(queued!=null){
                        queuedBytes=0;
                        for(File f:queued)queuedBytes+=f.length();
                    }
                }
                long bytes=queuedBytes;
                long free=spool.getUsableSpace();
                storagePressure=bytes>=LIMIT*3/4 || free<160*1024*1024L;
                if (bytes>=LIMIT || free<100*1024*1024L) throw new IOException();
                String name = String.format(Locale.US,"%013d_%s_%07d",epoch,session,seq);
                File tmp = new File(spool,name+".tmp");
                long before=Debug.threadCpuTimeNanos();
                try(FileOutputStream file=new FileOutputStream(tmp)){
                    if(part!=null)part.write(file,header,rows);
                    else PartWriter.write(file,header,rows);
                }
                File target=new File(spool,name+(part==null?".gz":".brn"));
                long size=tmp.length();
                if(!tmp.renameTo(target))throw new IOException();
                queuedBytes+=size;
                if(stats!=null)stats.encoded(size,Debug.threadCpuTimeNanos()-before);
            } catch (IOException e) {
                main.post(() -> { if (PulseService.active==owner) owner.fail("Check watch storage"); });
            } finally {
                if(batch!=null)main.post(()->writes--);
            }
        });
    }
    void drainAndStop(Runnable written){
        if(batch!=null){
            drained=written;
            // Anchor the final battery sample at stop, before the flush wait.
            battery();
            drain=new NightBatch.Drain(SystemClock.elapsedRealtimeNanos(),streams.values(),beats!=null);
            // Some HALs refuse flush or omit callbacks. Leave all listeners
            // registered for a full delivery window in that case.
            main.postDelayed(drainTimeout,NightBatch.DRAIN_MS);
            try{manager.flush(this);}catch(RuntimeException ignored){}
            if(beats!=null)beats.end(epoch+(drain.cutoff-origin)/1000000L,()->{
                drain.sdkDone();
                finishDrain();
            });
            return;
        }
        if(beats==null){stop(written);return;}
        manager.unregisterListener(this);
        final long end=SystemClock.elapsedRealtimeNanos()-origin;
        beats.end(epoch+end/1000000L,()->complete(written,end));
    }
    @Override public void onFlushCompleted(Sensor sensor){
        Integer index=streams.get(sensor);
        if(closed || drain==null || index==null)return;
        drain.flushed(index);
        finishDrain();
    }
    private void finishDrain(){
        if(!closed && drain.ready())complete(drained,drain.cutoff-origin);
    }
    private final Runnable drainTimeout=()->{
        if(!closed){
            stats.unconfirmed(drain.missing());
            boolean covered=raw!=null && raw.getMinDelay()==40000 && raw.getMaxDelay()==40000
                && drain.onlyRawUnconfirmed(streams.get(raw),rawTail);
            try{
                meta.put("unconfirmed_streams",drain.pendingStreams());
                if(covered)meta.put("raw_stop_bracketed",true);
            }catch(JSONException e){throw new IllegalStateException(e);}
            if(!covered)interruptNight();
            complete(drained,drain.cutoff-origin);
        }
    };
    void interruptNight(){
        if(!nightMode||meta.has("benchmark"))return;
        try{meta.put("interrupted",true);}
        catch(JSONException e){throw new IllegalStateException(e);}
    }
    void stop(Runnable written){complete(written,(drain==null?SystemClock.elapsedRealtimeNanos():drain.cutoff)-origin);}
    private void complete(Runnable written,long end) {
        if(closed)return;
        if(drain==null)battery();
        closed=true;
        if(cues!=null)cues.saveReport();
        main.removeCallbacks(drainTimeout);
        if(watchingDisplay)owner.getSystemService(DisplayManager.class).unregisterDisplayListener(this);
        if(beats!=null)beats.stop();
        manager.unregisterListener(this);
        if(rowsBySensor!=null){
            JSONArray totals=new JSONArray();
            for(int n:rowsBySensor)totals.put(n);
            try{meta.put("recorded_rows",count).put("rows_by_sensor",totals);}
            catch(JSONException e){throw new IllegalStateException(e);}
        }
        data.append(end).append(" -2 0 1\n");
        flush();
        if (written != null) disk.execute(() -> main.post(written));
    }
}
