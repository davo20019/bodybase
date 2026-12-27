package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;

public final class PulseService extends Service implements SensorEventListener {
    static PulseService active;
    static String message = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    final Signal signal = new Signal();
    private SensorManager sensors;
    private PowerManager.WakeLock cpu;
    private long sentCount, lastSent, maxGapMs, sensorEvents;
    long eventCount(){return sensorEvents;}

    // Diagnostics are counters only. Never log pulse values, addresses or timestamps.
    void delivered() {
        long t = now();
        if (lastSent != 0) maxGapMs = Math.max(maxGapMs, t - lastSent);
        lastSent = t;
        sentCount++;
    }
    @Override protected void dump(java.io.FileDescriptor fd, java.io.PrintWriter out, String[] args) {
        if(recording!=null&&recording.beats!=null){
            NightBeats b=recording.beats;
            if(trial!=null)out.println("optical="+trial.phase+" samples="+b.ppgSeen+" valid="+b.ppgGood+" errors="+b.ppgErrors);
            out.println("skinValid="+b.skinGood+" skinReported="+b.skinSeen+" skinErrors="+b.skinErrors);
            out.println("ibiValid="+b.good+" ibiReported="+b.seen+" ibiErrors="+b.errors);
        }
        if(night)out.println("night=true smartStop="+smartStop+" wifiRequested="+(wifi!=null)+" acks="+batchAcks+
            " wifiRequests="+wifiRequests+" wifiMs="+(wifiTotalMs+(wifi==null?0:now()-wifiRequestedAt))+
            " retryPending="+retries.pending()+
            " raw="+(recording!=null && recording.hasRaw())+" queued="+getDir("outbox",0).list().length+
            " test="+(test==null?"off":test.report()));
        out.println("sharing=" + (sharing()) +
            " cpuHeld=" + (cpu != null && cpu.isHeld()) + " deliveries=" + sentCount +
            " maxGapMs=" + maxGapMs + " events=" + sensorEvents +
            " signalPresent=" + (signal.current(now()) > 0));
    }

    private void holdCpu(boolean sessionActive) {
        if (!sessionActive) {
            if (cpu != null && cpu.isHeld()) cpu.release();
            return;
        }
        long remaining = syncOnly ? deadline-now()+1000 : duration() + (night?125000L:0) - (now() - start);
        if (remaining <= 0) { finish("Session complete"); return; }
        if (cpu == null) {
            cpu = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "WorkoutPulse:Sharing");
            cpu.setReferenceCounted(false);
        }
        if (!cpu.isHeld()) cpu.acquire(remaining);
    }
    boolean scheduled;
    private boolean smartStop;

    // A manual or Pixel start may precede the 10 PM alarm. Adopt it at the
    // alarm instead of opening a second session. Ignore daytime tests.
    void manageNight(){
        if(!night || trial!=null || syncOnly || closing || recording==null)return;
        NightWindow current=NightSchedule.window();
        if(!current.manage(System.currentTimeMillis(),NightSchedule.enabled(this),night,false,false))return;
        smartStop=true;
        window=current;
        power.invalidate();
        NightSchedule.started(this);
    }
    void phoneAwake(){
        if(!smartStop || closing || trial!=null || recording==null || !NightSchedule.enabled(this))return;
        if(NightSchedule.window().wakeTime(System.currentTimeMillis()))recording.motion.phoneAwake(now());
    }
    String remoteId;
    String workoutId;
    private SensorEventListener wristCheck;
    private void checkWrist(Intent intent){
        startForeground(8,notification("Checking wrist contact"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
        sensors=getSystemService(SensorManager.class);
        Sensor sensor=sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT);
        active=this;
        wristCheck=new SensorEventListener(){
            public void onAccuracyChanged(Sensor s,int accuracy){}
            public void onSensorChanged(SensorEvent e){
                if(active!=PulseService.this || wristCheck!=this)return;
                var power=getSystemService(BatteryManager.class);
                int level=power.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if(e.values.length==0 || !WorkoutPolicy.ready(level,power.isCharging(),e.values[0])){
                    finish("Workout pulse unavailable");return;
                }
                sensors.unregisterListener(this);
                wristCheck=null;
                beginSession(intent);
            }
        };
        if(sensor==null || !sensors.registerListener(wristCheck,sensor,SensorManager.SENSOR_DELAY_NORMAL,0)){
            finish("No wrist contact sensor");return;
        }
        main.postDelayed(()->{if(wristCheck!=null)finish("Wrist contact unavailable");},8000);
    }
    Recording recording;
    boolean syncOnly;
    boolean night, closing, written, collect;
    private long deadline, nextBatch, syncUntil;
    private NightTest test;
    OpticalTrial trial;
    String syncState(){
        return (wifi==null?"Joining Wi-Fi":wifi.status)+" · "+Math.max(0,(deadline-now()+999)/1000)+" s left";
    }
    private final NightRetry retries=new NightRetry();
    boolean retryPending(){return retries.pending();}
    private int batchAcks;
    private long wifiRequestedAt,wifiTotalMs;
    private int wifiRequests;
    void connectionFailed(){
        if(night && !syncOnly)retries.failed();
    }
    private static final long BATCH_MS=30*60_000L;
    void batchAcknowledged(boolean last,boolean refill){
        batchAcks++;
        retries.progress();
        if(last)batchComplete();
        else if(refill && wifi!=null)wifi.emit(now(),0,0);
    }
    void batchComplete(){
        // A final disk write can arrive after the upload snapshot. Check the actual
        // files before releasing Wi-Fi or claiming success.
        if(active!=this || wifi==null || (closing&&!written))return;
        if(!wifi.drained()){
            wifi.emit(now(),0,0);
            return;
        }
        retries.cancel();
        if(closing)finish("Saved on Mac");
        else endSync();
    }
    void beginSync(){
        if(active!=this)return;
        long t=now();
        syncUntil=closing?deadline:t+120000;
        retries.begin(t);
        if(wifi==null)requestBatchWifi(t);
    }
    private void requestBatchWifi(long t){
        wifi=new WifiLink(this);
        wifiRequestedAt=t;
        wifiRequests++;
        try{wifi.open();}catch(RuntimeException ignored){pauseSync(t);}
        if(closing)MainActivity.stateChanged();
    }
    private void pauseSync(long t){
        if(!syncOnly)retries.pause(t,syncUntil);
        endSync();
    }
    void endSync(){
        if(wifi!=null){
            wifi.close();
            wifi=null;
            wifiTotalMs+=now()-wifiRequestedAt;
            refresh();
        }
    }
    void nightTick(long t){
        // Keep the radio idle while measuring. Once written, let the normal Night
        // upload loop run until the receiver acknowledges every part.
        if(trial!=null&&!closing){
            if(trial.tick(t))stopSession();
            return;
        }
        if(test!=null && recording!=null)test.tick(t);
        if(!closing && t>=nextBatch){
            nextBatch=t+BATCH_MS;
            recording.checkpoint(()->{if(!closing)beginSync();});
        }
        if(wifi==null && retries.resume(t,syncUntil)){
            if(WifiLink.drained(getDir("outbox",MODE_PRIVATE))){
                if(closing && written)finish("Saved on Mac");
                return;
            }
            requestBatchWifi(t);
        }
        if(wifi!=null){
            if(t>=syncUntil)endSync();
            else if(!syncOnly && retries.shouldPause(t,wifi.hasNetwork()))pauseSync(t);
            else wifi.emit(t,0,0);
        }
    }
    private final SessionPower power=new SessionPower();
    private BatteryManager battery;
    private NightWindow window;
    private boolean monitoring;
    private final BroadcastReceiver powerChanges=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())){
                power.batteryChanged(i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),
                    i.getIntExtra(BatteryManager.EXTRA_SCALE,-1),i.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1),
                    i.getIntExtra(BatteryManager.EXTRA_STATUS,-1));
            }else{
                power.invalidate();
                window=null;
            }
        }
    };
    private void monitorPower(){
        battery=getSystemService(BatteryManager.class);
        IntentFilter filter=new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(BatteryManager.ACTION_CHARGING);
        filter.addAction(BatteryManager.ACTION_DISCHARGING);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        try{
            registerReceiver(powerChanges,filter,Context.RECEIVER_NOT_EXPORTED);
            monitoring=true;
        }catch(RuntimeException ignored){ /* Fall back to polling at each tick. */ }
    }
    private boolean autoStop(){
        if(!smartStop)return false;
        long time=System.currentTimeMillis();
        if(window==null || !monitoring || !window.open(time))window=NightSchedule.window();
        if(!window.open(time)||power.charging())return true;
        if(recording!=null&&time>=window.morning()){
            recording.monitorMorning=true;
            return recording.motion.awake(now());
        }
        return false;
    }
    private long duration() { return night ? 12*3600000L : Signal.LIFETIME; }
    HeartServer link;
    WifiLink wifi;
    boolean sharing() { return wifi != null ? wifi.connected : link != null && link.sharing(); }
    boolean waiting() { return link != null && link.waiting(); }
    long start;
    private String previous = "";
    static long now() { return SystemClock.elapsedRealtime(); }

    @Override public IBinder onBind(Intent i) { return null; }

    private Notification notification(String state) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent show = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
            new Intent(this, PulseService.class).setAction("STOP"), flags);
        return new Notification.Builder(this, scheduled?"smart_night":"sessions").setSmallIcon(R.drawable.pulse)
            .setContentTitle("Workout Pulse").setContentText(state).setContentIntent(show)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "Stop", stop).build()).build();
    }

    private BedtimeCheck check;
    private void cancelCheck(){
        if(check!=null){check.close();check=null;}
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        boolean workout=intent!=null && "WORKOUT_WIFI".equals(intent.getAction());
        if(workout && (active!=null || check!=null))return START_NOT_STICKY;
        if(check!=null){
            if(intent!=null&&"STOP".equals(intent.getAction()))NightSchedule.started(this);
            cancelCheck();
        }
        if (intent == null || "STOP".equals(intent.getAction())) { stopSession(); return START_NOT_STICKY; }
        if (active == this) return START_NOT_STICKY;
        scheduled=intent.getBooleanExtra("scheduled",false);
        if(scheduled&&(!NightSchedule.enabled(this)||!NightSchedule.window().open(System.currentTimeMillis()))){
            stopSelf();return START_NOT_STICKY;
        }
        message = "";
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("sessions", "Workout sharing", NotificationManager.IMPORTANCE_DEFAULT));
        try {
            if(workout){
                workoutId=intent.getStringExtra("workoutId");
                checkWrist(intent);
                return START_NOT_STICKY;
            }
            if(scheduled){
                var nm=getSystemService(NotificationManager.class);
                nm.createNotificationChannel(new NotificationChannel("smart_night","Smart Night",NotificationManager.IMPORTANCE_LOW));
                startForeground(8,notification("Checking bedtime"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
                BedtimeCheck pending=new BedtimeCheck(this);
                check=pending;
                pending.begin();
                main.postDelayed(()->{
                    if(check!=pending)return;
                    boolean begin=pending.shouldStart(this);
                    cancelCheck();
                    if(begin)beginSession(intent);else finish("");
                },8000);
                return START_NOT_STICKY;
            }
        } catch(RuntimeException e){fail(workout?"Could not start workout":"Check Night setup");return START_NOT_STICKY;}
        return beginSession(intent);
    }

    private int beginSession(Intent intent){
        try {
            monitorPower();
            if("SYNC_ONLY".equals(intent.getAction())){
                startForeground(8, notification("Syncing saved readings"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                start=now();
                active=this;
                syncOnly=night=closing=written=true;
                deadline=start+100000;
                beginSync();
                holdCpu(true);
                MainActivity.stateChanged();
                main.post(tick);
                return START_NOT_STICKY;
            }
            if(DirectActivity.busy){finish("Finish sensor check first");return START_NOT_STICKY;}
            if(workoutId!=null || intent.getBooleanExtra("night",false))startForeground(8,notification(workoutId!=null?"Workout heart rate":"Starting Night"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
            else startForeground(8, notification("Starting sensor"));
            start = now();
            sensors = getSystemService(SensorManager.class);
            Sensor heart = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE);
            if (heart == null || !sensors.registerListener(this, heart, SensorManager.SENSOR_DELAY_NORMAL, 0)) {
                fail("No heart rate sensor");
                return START_NOT_STICKY;
            }
            active = this;
            if (intent.getBooleanExtra("wifi",false)) {
                collect = intent.getBooleanExtra("record",false);
                night = collect && intent.getBooleanExtra("night",false);
                if(night&&!scheduled&&intent.getBooleanExtra("opticalTrial",false)){
                    if(!OpticalTrial.allowed(this)){finish("Check PPG setup");return START_NOT_STICKY;}
                    trial=new OpticalTrial(this,intent.getBooleanExtra("validation",false));
                }
                if(night)remoteId=intent.getStringExtra("remote");
                if (collect) {
                    recording = new Recording(this,sensors);
                    recording.start(heart,night);
                }
                if(night){
                    smartStop=scheduled;
                    manageNight();
                    nextBatch=start+BATCH_MS;
                    if(trial==null&&getSharedPreferences("night",0).getBoolean("measure",false)){
                        getSharedPreferences("night",0).edit().remove("measure").apply();
                        test=new NightTest(this);
                    }
                }else{
                    wifi = new WifiLink(this);
                    wifi.open();
                }
            } else {
                link = new HeartServer(this);
                link.open();
            }
            if (active == this) { holdCpu(true); refresh(); main.post(tick); }
        } catch (SecurityException e) { fail("Check permissions"); }
          catch (RuntimeException e) { fail("Could not start link"); }
        return START_NOT_STICKY;
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (recording != null) recording.onSensorChanged(event);
        sensorEvents++;
        long t=now();
        int previousBpm=signal.current(t);
        long sample=event.timestamp / 1_000_000L;
        boolean measured=signal.record(event.values[0], event.accuracy, sample);
        if(measured && workoutId!=null && wifi!=null){
            long at=WorkoutPolicy.measured(System.currentTimeMillis(),t,sample);
            int bpm=signal.current(t);
            if(at>0 && event.accuracy>0 && bpm>0 && bpm<=300)wifi.reading(at,bpm);
        }
        if(trial==null && signal.current(t)!=previousBpm)MainActivity.stateChanged();
    }
    @Override public void onAccuracyChanged(Sensor sensor, int quality) {
        if (quality <= 0) {signal.record(0, quality, now());MainActivity.stateChanged();}
    }

    void refresh() {
        if (active != this) return;
        MainActivity.stateChanged();
        String state = syncOnly ? "Syncing saved readings" : collect ? (night ? "Night recording" : "Recording sensors") + (sharing() ? " · Wi-Fi" : " · On watch") : waiting() ? "Open to approve the receiver" :
            sharing() ? "Sharing with one receiver" : "Waiting for Workout Tracker";
        if (!state.equals(previous)) {
            getSystemService(NotificationManager.class).notify(8, notification(state));
            previous = state;
        }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            long t = now();
            if (active != PulseService.this) return;
            if(workoutId!=null && WorkoutPolicy.expired(t,start,lastSent)){
                finish("Mac unreachable");return;
            }
            if(closing){
                boolean timeout=t>=deadline;
                boolean saved=written && wifi!=null && (!night || timeout) && wifi.drained();
                if(timeout || saved || (written && wifi==null && !retries.pending())){
                    finish(saved ? "Saved on Mac" : "Queued for next sync");
                    return;
                }
            }
            if(!monitoring || power.due(t)){
                power.update(t,battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                    smartStop && battery.isCharging());
            }
            if (power.low()) { finish("Battery at 15% or less"); return; }
            if (!closing && (t - start >= duration() || autoStop())) { if(night) {stopSession();main.postDelayed(this,1000);} else finish("Session complete"); return; }
            if (link != null && t - start > 15000 && !link.ready()) { fail("Restart Bluetooth"); return; }
            try {
                if (recording != null) recording.tick(t);
                if(night)nightTick(t);
                else if (wifi != null) wifi.emit(t, closing ? 0 : signal.current(t), sensorEvents);
                else link.emit(signal.packet(t));
                if (active == PulseService.this) main.postDelayed(this, 1000);
            } catch (RuntimeException e) { fail("Check connection"); }
        }
    };

    void stopSession() {
        if(closing)return;
        if (recording == null) { finish(""); return; }
        closing=true;
        retries.cancel();
        MainActivity.stateChanged();
        deadline=now()+(night?120000:15000);
        sensors.unregisterListener(this);
        recording.drainAndStop(() -> {
            written=true;
            if(night && active==this){
                beginSync();
                if(wifi!=null)wifi.emit(now(),0,0);
            }
        });
        recording=null;
    }

    void fail(String error) { if(scheduled)NightSchedule.warn(this,error);finish(error); }
    void finish(String note) {
        message = note;
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }
    private void release() {
        cancelCheck();
        if (active == this) active = null;
        MainActivity.stateChanged();
        main.removeCallbacksAndMessages(null);
        if(trial!=null){trial.close();trial=null;}
        if(test!=null){test.close();test=null;}
        holdCpu(false);
        if(monitoring){unregisterReceiver(powerChanges);monitoring=false;}
        if (recording != null) { recording.stop(null); recording=null; }
        if(wristCheck!=null){sensors.unregisterListener(wristCheck);wristCheck=null;}
        if (sensors != null) sensors.unregisterListener(this);
        if (wifi != null) { wifi.close(); wifi = null; }
        if (link != null) { link.close(); link = null; }
    }
    @Override public void onDestroy() { release(); super.onDestroy(); }
}
