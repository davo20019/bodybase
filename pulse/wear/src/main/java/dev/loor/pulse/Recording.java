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
final class Recording implements SensorEventListener {
    private final String session = UUID.randomUUID().toString();
    private final long epoch = System.currentTimeMillis(), origin = SystemClock.elapsedRealtimeNanos();
    private final PulseService owner;
    private final SensorManager manager;
    private final File spool;
    private final JSONObject meta = new JSONObject();
    private final Map<Sensor,Integer> streams = new IdentityHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Display display;
    private int sequence, count;
    private boolean closed;
    private long lastFlush;
    private Sensor raw;
    private boolean nightMode;
    boolean monitorMorning;
    final NightMotion motion=new NightMotion();
    NightBeats beats;
    private int beatIndex,skinIndex;
    long elapsedMs(){return (SystemClock.elapsedRealtimeNanos()-origin)/1000000L;}
    private int opticalIndex=-1;
    boolean optical(long stamp,int status,Integer green){
        if(closed||opticalIndex<0||stamp<epoch)return false;
        data.append((stamp-epoch)*1000000L).append(' ').append(opticalIndex).append(' ').append(status)
            .append(' ');
        if(green==null)data.append("NaN");else data.append(green.intValue());
        data.append('\n');
        count++;
        if(data.length()>=400000)flush();
        return true;
    }
    void trialWindow(int phase,long duration,int from,int to,int pulses){
        data.append(SystemClock.elapsedRealtimeNanos()-origin).append(" -5 ").append(phase)
            .append(' ').append(duration).append(' ').append(from).append(' ').append(to)
            .append(' ').append(pulses).append('\n');
    }
    boolean skin(long stamp,int status,float wrist,float ambient){
        if(closed||stamp<epoch)return false;
        data.append((stamp-epoch)*1000000L).append(' ').append(skinIndex).append(' ').append(status)
            .append(' ').append(wrist).append(' ').append(ambient).append('\n');
        count++;
        if(data.length()>=400000)flush();
        return true;
    }
    void batch(long first,long last){
        if(!closed && first>=epoch && last>=first && last<=System.currentTimeMillis()+1000)
            data.append((first-epoch)*1000000L).append(" -4 0 ").append(last-epoch).append('\n');
    }
    boolean beat(long stamp,StringBuilder row){
        if(closed||stamp<epoch)return false;
        data.append((stamp-epoch)*1000000L).append(' ').append(beatIndex).append(' ').append(row).append('\n');
        count++;
        if(data.length()>=400000)flush();
        return true;
    }
    boolean hasRaw(){return raw!=null;}
    static final int[] NIGHT_TYPES={Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_LIGHT,Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT};
    private StringBuilder data = new StringBuilder(32000);
    private static final ExecutorService disk = Executors.newSingleThreadExecutor();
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

    void start(Sensor pulse, boolean night) {
        nightMode=night;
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
            for (Sensor sensor : selected) {
                int period = switch(sensor.getType()) {
                    case Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
                         Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> night ? 100000 : 40000;
                    case Sensor.TYPE_LIGHT, Sensor.TYPE_PRESSURE -> 1000000;
                    default -> night ? 500000 : 200000;
                };
                boolean ok = sensor == pulse;
                if (!ok) try { ok = manager.registerListener(this,sensor,period,night?5000000:500000); }
                catch (SecurityException | IllegalArgumentException ignored) {}
                if (ok) {
                    streams.put(sensor,sensors.length());
                    if ("com.samsung.sensor.hr_raw".equals(sensor.getStringType())) raw=sensor;
                }
                sensors.put(new JSONObject().put("name",sensor.getName()).put("type",sensor.getStringType())
                    .put("id",sensor.getType()).put("registered",ok).put("requested_us",sensor==pulse?200000:period));
            }
            var config=owner.getSharedPreferences("night",0);
            boolean intervals=BuildConfig.HAS_SAMSUNG&&night&&!validation&&config.getBoolean("ibi",false);
            boolean temperature=BuildConfig.HAS_SAMSUNG&&night&&!validation&&config.getBoolean("skin",false)&&NightSchedule.allowed(owner,NightSchedule.SKIN);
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
            if(intervals||temperature||owner.trial!=null){
                beats=new NightBeats(owner,this,intervals,temperature);
                if(validation)beats.startOptical();
                beats.connect();
            }
        } catch (JSONException e) { throw new IllegalStateException(e); }
        lastFlush = PulseService.now();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    @Override public void onSensorChanged(SensorEvent e) {
        if (closed) return;
        Integer index = streams.get(e.sensor);
        if (index == null) return;
        if(nightMode&&e.sensor.getType()==Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)
            motion.worn=(int)e.values[0];
        if(monitorMorning&&e.sensor.getType()==Sensor.TYPE_ACCELEROMETER)
            motion.motion(e.timestamp/1000000,e.values[0],e.values[1],e.values[2],true);
        data.append(e.timestamp-origin).append(' ').append(index).append(' ').append(e.accuracy);
        SensorRows.append(data,e.values);
        count++;
        if (data.length() >= 400000) flush();
    }

    private long nextBattery;
    private void battery(){
        if(!nightMode)return;
        BatteryManager b=owner.getSystemService(BatteryManager.class);
        data.append(SystemClock.elapsedRealtimeNanos()-origin).append(" -3 0 ")
            .append(b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).append(' ')
            .append(b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)).append(' ')
            .append(b.isCharging()?1:0).append(' ').append(owner.wifi==null?0:1).append('\n');
    }
    void tick(long now) {
        if(now>=nextBattery){battery();nextBattery=now+60000;}
        // Synthetic state channel -1 documents gaps, screen changes and sensor coverage.
        data.append(SystemClock.elapsedRealtimeNanos()-origin).append(" -1 0 ")
            .append(display.getState()).append(' ').append(count).append('\n');
        if (now - lastFlush >= (nightMode ? 60000 : sequence==0 ? 4000 : 10000)) flush();
    }
    void checkpoint(Runnable written){
        flush();
        disk.execute(()->main.post(written));
    }
    private void flush() {
        if (data.length()==0) return;
        lastFlush=PulseService.now();
        StringBuilder rows = data;
        data = new StringBuilder(32000);
        int seq = sequence++;
        String header;
        try { header = meta.put("part",seq).put("final",closed).toString(); }
        catch (JSONException e) { throw new IllegalStateException(e); }
        disk.execute(() -> {
            try {
                long bytes=0;
                File[] queued = spool.listFiles();
                if (queued != null) for (File f : queued) bytes+=f.length();
                if (bytes>=LIMIT || spool.getUsableSpace()<100*1024*1024L) throw new IOException();
                String name = String.format(Locale.US,"%013d_%s_%07d",epoch,session,seq);
                File tmp = new File(spool,name+".tmp");
                try(FileOutputStream file=new FileOutputStream(tmp)){
                    PartWriter.write(file,header,rows);
                }
                if (!tmp.renameTo(new File(spool,name+".gz"))) throw new IOException();
            } catch (IOException e) {
                main.post(() -> { if (PulseService.active==owner) owner.fail("Check watch storage"); });
            }
        });
    }
    void drainAndStop(Runnable written){
        if(beats==null){stop(written);return;}
        manager.unregisterListener(this);
        final long end=SystemClock.elapsedRealtimeNanos()-origin;
        beats.end(epoch+end/1000000L,()->complete(written,end));
    }
    void stop(Runnable written){complete(written,SystemClock.elapsedRealtimeNanos()-origin);}
    private void complete(Runnable written,long end) {
        if(closed)return;
        battery();
        closed=true;
        if(beats!=null)beats.stop();
        manager.unregisterListener(this);
        data.append(end).append(" -2 0 1\n");
        flush();
        if (written != null) disk.execute(() -> main.post(written));
    }
}
