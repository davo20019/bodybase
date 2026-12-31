package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;

public final class PulseService extends Service implements SensorEventListener {
    static PulseService active;
    enum Outcome { IDLE, COMPLETE, SAVED, PENDING, CONNECTED, ERROR }
    record Result(Outcome outcome,String text){}
    static Result result=new Result(Outcome.IDLE,"");
    private final Handler main = new Handler(Looper.getMainLooper());
    final Signal signal = new Signal();
    private SensorManager sensors;
    private PowerManager.WakeLock cpu;
    private boolean optimizedNight, sleeping, batteryStop;
    NightStats stats;
    boolean summaryActive;
    boolean coordinatesDayPulse(){return optimizedNight && (recording!=null || closing);}
    private long lastTick;
    private Recording draining;
    void keepAwake(){
        if(active==this && sleeping){
            sleeping=false;
            holdCpu(true);
        }
    }
    // Handler delays use uptime and pause in suspend. Run one elapsed-time
    // check on a motion batch, never a synthetic tick per missed second.
    void motionWake(long now){
        if(!sleeping || closing || active!=this || now-lastTick<600)return;
        keepAwake();
        main.removeCallbacks(tick);
        main.post(tick);
    }
    private void scheduleTick(long now){
        boolean idle=optimizedNight && !closing && recording!=null && recording.idleDisplay()
            && !summaryActive && !checkpointOpen && wifi==null && !retries.pending()
            && (sleepSignal==null || !sleepSignal.busy());
        main.postDelayed(tick,idle?2000:1000);
        if(stats!=null && recording!=null)stats.eligibility(recording.suspendEligible());
        if(optimizedNight && recording!=null && recording.canSuspend(now,idle)){
            sleeping=true;
            holdCpu(false);
        }
    }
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
        if(stats!=null)out.println(stats.report());
        if(optimizedNight && recording!=null)out.println("nightBatch=true suspendEligible="+recording.suspendEligible()
            +" betweenBatches="+sleeping);
        if(nightPower!=null)out.println("minutesToReserve="+nightPower.minutesToReserve()+
            " slowerSync="+nightPower.hourly()+" localOnly="+nightPower.localOnly());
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
        if (remaining <= 0) { finish(Outcome.COMPLETE,"Session complete"); return; }
        if (cpu == null) {
            cpu = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "BodyReadout:Sharing");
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
    WorkoutScreen workoutScreen;
    private boolean confirmed;
    void displayWorkout(WorkoutScreen screen){
        if(workoutId==null||closing)return;
        workoutScreen=screen;
        if(!confirmed&&screen.elapsed()>=20&&screen.phase().equals("Recording")){
            confirmed=true;
            try{
                getSystemService(VibratorManager.class).getDefaultVibrator()
                    .vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
            }catch(RuntimeException ignored){}
        }
        refresh();
    }
    void workoutEnded(){
        if(workoutId==null)return;
        var screen=workoutScreen;
        finish(Outcome.COMPLETE,screen==null?"Workout ended":screen.machine()+" · "+WorkoutScreen.clock(screen.elapsed()));
    }
    private String workoutStatus(){
        boolean online=wifi!=null&&wifi.connected;
        if(workoutScreen==null)return online?"Workout · Sharing pulse":"Workout · Connecting";
        return workoutScreen.machine()+" · "+workoutScreen.status(now(),online);
    }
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
                    finish(power.isCharging()?"Remove from charger":level<=15?"Charge watch":"Wear watch snugly");
                    return;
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
    private SleepSignal sleepSignal;
    boolean syncOnly;
    boolean night, closing, written, collect;
    private long deadline, nextBatch, syncUntil, finalLimit;
    private NightTest test;
    OpticalTrial trial;
    private final NightRetry retries=new NightRetry();
    boolean retryPending(){return retries.pending();}
    private int batchAcks;
    private long wifiRequestedAt,wifiTotalMs;
    private int wifiRequests;
    private NightPower nightPower;
    private int firstAck;
    private long pressureCheck,reportAt;
    private boolean checkpointOpen;

    String nightStatus(long t){
        return nightPower==null?"On watch":nightPower.status(t);
    }
    void nightBattery(int level,boolean charging){
        if(nightPower==null)return;
        long t=now(),wall=System.currentTimeMillis();
        long remaining=duration()-(t-start);
        NightWindow schedule=window!=null?window:NightSchedule.window();
        if(schedule.open(wall))remaining=Math.min(remaining,schedule.end()-wall);
        if(charging && !nightPower.charging() && t>start+NightPower.MINUTE)nextBatch=t;
        nightPower.sample(t,level,charging,remaining);
        // Persist a small, private snapshot so a reboot still leaves a report.
        if(!closing && t>=reportAt){
            reportAt=t+NightPower.HALF_HOUR;
            savePower("Interrupted · last checkpoint");
        }
    }
    private void savePower(String state){
        if(nightPower==null)return;
        long ms=wifiTotalMs+(wifi==null?0:now()-wifiRequestedAt);
        try{
            NightSchedule.prefs(this).edit().putLong("powerAt",System.currentTimeMillis())
                .putString("powerSummary",nightPower.summary(now()-start)+"\n"+state)
                .putString("powerReport",state+"\n"+nightPower.report(ms)+(stats==null?"":stats.report())).apply();
        }catch(RuntimeException ignored){ /* Diagnostics must never interrupt a recording. */ }
    }
    private void finishCheckpoint(boolean drained){
        if(!checkpointOpen)return;
        checkpointOpen=false;
        nightPower.completed(drained || batchAcks>firstAck);
    }
    // Drop only this checkpoint's network lease. The recorder, its wake lock
    // and the independent phone sleep signal stay active between retry slots.
    boolean dropCheckpoint(WifiLink source){
        if(source!=wifi || !night || closing || syncOnly)return false;
        pauseSync(now());
        return true;
    }
    void connectionFailed(WifiLink source){
        if(source!=wifi || !night || syncOnly)return;
        if(closing)retries.failed();
        else pauseSync(now());
    }
    private static final long BATCH_MS=NightPower.HALF_HOUR;
    void batchAcknowledged(boolean last,boolean refill){
        batchAcks++;
        // A full night can exceed the regular two-minute window. Extend only
        // while the paired receiver acknowledges durable parts.
        if(optimizedNight && closing && written && finalLimit>deadline){
            deadline=NightPower.receiptDeadline(now(),deadline,finalLimit);
            syncUntil=deadline;
        }
        retries.progress(now());
        if(last)batchComplete();
        else if(refill && wifi!=null)wifi.emit(now(),0,0);
    }
    private String savedMessage(){
        return Look.saved(this);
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
        finishCheckpoint(true);
        if(closing)finish(Outcome.SAVED,savedMessage());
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
        if(checkpointOpen)nightPower.requested();
        wifi=new WifiLink(this);
        wifiRequestedAt=t;
        wifiRequests++;
        try{wifi.open();}catch(RuntimeException ignored){pauseSync(t);}
        if(closing)MainActivity.stateChanged();
    }
    private void pauseSync(long t){
        if(checkpointOpen)nightPower.failedAttempt();
        if(!syncOnly)retries.pause(t,syncUntil);
        endSync();
        if(!retries.pending())finishCheckpoint(false);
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
        boolean pressure=recording!=null && recording.storagePressure;
        if(!closing && !checkpointOpen && (t>=nextBatch || (pressure && t>=pressureCheck))){
            nextBatch=t+BATCH_MS;
            pressureCheck=t+5*NightPower.MINUTE;
            // Recording.tick continues to flush every minute even when all
            // bulk transfers are deferred. No changes to SleepSignal renewals.
            if(nightPower.deferBulk(optimizedNight,pressure)){
                stats.deferred();
                DayPulseService day=DayPulseService.active;
                if(day!=null && !nightPower.localOnly())day.summary(this);
            }else if(nightPower.request(t,pressure)){
                checkpointOpen=true;
                firstAck=batchAcks;
                recording.checkpoint(()->{if(checkpointOpen && !closing && active==this)beginSync();});
            }
        }
        if(checkpointOpen && nightPower.localOnly() && !pressure){
            retries.cancel();
            endSync();
            finishCheckpoint(false);
        }
        if(wifi==null && retries.pending() && t>=syncUntil){
            retries.cancel();
            finishCheckpoint(false);
        }
        if(wifi==null && retries.resume(t,syncUntil)){
            if(WifiLink.drained(getDir("outbox",MODE_PRIVATE))){
                finishCheckpoint(true);
                if(closing && written)finish(Outcome.SAVED,savedMessage());
                return;
            }
            requestBatchWifi(t);
        }
        if(wifi!=null){
            if(t>=syncUntil){
                if(checkpointOpen)nightPower.failedAttempt();
                endSync();
                finishCheckpoint(false);
            }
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
    private long duration() { return night ? NightWindow.MAX_MS : Signal.LIFETIME; }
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

        var builder=new Notification.Builder(this, scheduled?"smart_night":"sessions").setSmallIcon(R.drawable.status_mark)
            .setContentTitle("BodyReadout").setContentText(state).setContentIntent(show)
            .setVisibility(workoutId!=null?Notification.VISIBILITY_SECRET:Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setOngoing(true);
        if(!closing){
            String label=check!=null?"Skip tonight":collect?"End recording":"End sharing";
            boolean guard=collect||workoutId!=null;
            PendingIntent action=guard?PendingIntent.getActivity(this,2,
                new Intent(this,MainActivity.class).setAction("CONFIRM_END").putExtra("session",start),flags)
                :PendingIntent.getService(this,1,new Intent(this,PulseService.class)
                    .setAction(check!=null?"SKIP_TONIGHT":"END_SHARING"),flags);
            builder.addAction(new Notification.Action.Builder(null,label,action).build());
        }
        return builder.build();
    }

    private BedtimeCheck check;
    private void cancelCheck(){
        if(check!=null){check.close();check=null;}
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if(DayPulseService.active!=null)DayPulseService.active.interruptTrial();
        RecoveryJob.yieldToUser();
        boolean workout=intent!=null && "WORKOUT_WIFI".equals(intent.getAction());
        if(workout && (active!=null || check!=null))return START_NOT_STICKY;
        if(intent!=null&&"SKIP_TONIGHT".equals(intent.getAction())){
            if(check!=null){
                NightSchedule.started(this);
                cancelCheck();
                stopSession();
            }else if(active==null)stopSelf();
            return START_NOT_STICKY;
        }
        if(intent!=null&&"END_SHARING".equals(intent.getAction())){
            if(active==this&&!collect&&workoutId==null&&!closing)stopSession();
            else if(active==null&&check==null)stopSelf();
            return START_NOT_STICKY;
        }
        if(check!=null)cancelCheck();
        if(intent==null||"STOP".equals(intent.getAction())){stopSession();return START_NOT_STICKY;}
        if (active == this) return START_NOT_STICKY;
        scheduled=intent.getBooleanExtra("scheduled",false);
        if(scheduled&&(!NightSchedule.enabled(this)||!NightSchedule.window().open(System.currentTimeMillis()))){
            stopSelf();return START_NOT_STICKY;
        }
        result=new Result(Outcome.IDLE,"");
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

                BedtimeCheck pending=new BedtimeCheck(this);
                check=pending;
                startForeground(8,notification("Checking bedtime"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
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
                syncOnly=night=closing=written=true;
                startForeground(8, notification("Syncing saved readings"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                start=now();
                active=this;

                deadline=start+100000;
                beginSync();
                holdCpu(true);
                MainActivity.stateChanged();
                main.post(tick);
                return START_NOT_STICKY;
            }
            if(DirectActivity.busy){finish("Finish sensor check first");return START_NOT_STICKY;}
            start=now();
            collect=intent.getBooleanExtra("wifi",false)&&intent.getBooleanExtra("record",false);
            if(workoutId!=null || intent.getBooleanExtra("night",false))startForeground(8,notification(workoutId!=null?"Workout heart rate":"Starting Night"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
            else startForeground(8, notification("Starting sensor"));

            sensors = getSystemService(SensorManager.class);
            Sensor heart = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE);
            boolean useWifi=intent.getBooleanExtra("wifi",false);

            night=collect && intent.getBooleanExtra("night",false);
            boolean optical=night && !scheduled && intent.getBooleanExtra("opticalTrial",false);
            boolean measuring=night && getSharedPreferences("night",0).getBoolean("measure",false);
            optimizedNight=NightBatch.enabled(night,optical,measuring);
            if(optimizedNight)stats=new NightStats();
            if (heart == null || (!optimizedNight && !sensors.registerListener(this, heart, SensorManager.SENSOR_DELAY_NORMAL, 0))) {
                fail("No heart rate sensor");
                return START_NOT_STICKY;
            }
            active = this;
            if (useWifi) {
                if(optical){
                    if(!OpticalTrial.allowed(this)){finish("Check PPG setup");return START_NOT_STICKY;}
                    trial=new OpticalTrial(this,intent.getBooleanExtra("validation",false));
                }
                if(night)remoteId=intent.getStringExtra("remote");
                if (collect) {
                    recording = new Recording(this,sensors);
                    if(!recording.start(heart,night,optimizedNight)){
                        recording=null;
                        fail("No heart rate sensor");
                        return START_NOT_STICKY;
                    }
                }
                if(night){
                    if(trial==null)nightPower=new NightPower(start);
                    if(trial==null && remoteId==null && Look.toPhone(this))
                        sleepSignal=new SleepSignal(this,recording.session,optimizedNight);
                    smartStop=scheduled;
                    manageNight();
                    nextBatch=start+BATCH_MS;
                    if(trial==null && measuring){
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
        updatePulse(event);
    }
    void updatePulse(SensorEvent event){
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
        String state;
        if(closing)state=written?"Syncing":"Saving…";
        else if(workoutId!=null)state=workoutStatus();
        else if(collect)state=(night?"Sleep recording":"Recording")+
            (sharing()&&wifi!=null?" · "+wifi.transport():" · On watch");
        else if(waiting())state="Open to approve the receiver";
        else state=sharing()?"Sharing with one receiver":"Waiting for BodyReadout";
        if (!state.equals(previous)) {
            getSystemService(NotificationManager.class).notify(8, notification(state));
            previous = state;
        }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            long t = now();
            if (active != PulseService.this) return;
            keepAwake();
            lastTick=t;
            if(workoutId!=null && !workoutStatus().equals(previous))refresh();
            if(workoutId!=null && WorkoutPolicy.expired(t,start,lastSent)){
                finish(Look.toPhone(PulseService.this)?"Phone unreachable":"Mac unreachable");return;
            }
            if(closing){
                boolean timeout=t>=deadline;
                boolean saved=written && wifi!=null && (!night || timeout) && wifi.drained();
                if(timeout || saved || (written && wifi==null && !retries.pending())){
                    finish(saved?Outcome.SAVED:Outcome.PENDING,saved?savedMessage():"Sync pending");
                    return;
                }
            }
            if(!monitoring || power.due(t)){
                power.update(t,battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                    smartStop && battery.isCharging());
            }
            if (power.low() && !(syncOnly && RecoveryJob.powered(PulseService.this))) {
                if(optimizedNight && (recording!=null || draining!=null)){
                    batteryStop=true;
                    if(wifi!=null)endSync();
                    if(!closing)stopSession();
                    main.postDelayed(this,1000);
                    return;
                }
                finish("Battery at 15% or less");
                return;
            }
            if(!closing&&(t-start>=duration()||autoStop())){
                if(recording!=null){
                    stopSession();
                    main.postDelayed(this,1000);
                }else finish(Outcome.COMPLETE,"Session complete");
                return;
            }
            if (link != null && t - start > 15000 && !link.ready()) { fail("Restart Bluetooth"); return; }
            try {
                if(sleepSignal!=null)sleepSignal.poll(t);
                if (recording != null) recording.tick(t);
                if(night)nightTick(t);
                else if (wifi != null) wifi.emit(t, closing ? 0 : signal.current(t), sensorEvents);
                else link.emit(signal.packet(t));
                if (active == PulseService.this) scheduleTick(t);
            } catch (RuntimeException e) { fail("Check connection"); }
        }
    };

    void stopSession() {
        if(closing)return;
        if (recording == null) { finish(""); return; }
        keepAwake();
        closing=true;
        refresh();
        if(stats!=null)stats.stop();
        finishCheckpoint(false);
        endSleepSignal();
        retries.cancel();
        MainActivity.stateChanged();
        deadline=now()+(night?120000:15000);
        if(optimizedNight)finalLimit=Math.min(now()+10*NightPower.MINUTE,start+duration()+120000);
        sensors.unregisterListener(this);
        if(optimizedNight){
            draining=recording;
            if(batteryStop)recording.interruptNight();
        }
        recording.drainAndStop(() -> {
            if(active!=this)return;
            if(optimizedNight){
                if(draining==null)return;
                draining=null;
                if(batteryStop){
                    savePower("Interrupted · battery cutoff");
                    finish("Battery at 15% or less");
                    return;
                }
            }
            written=true;
            refresh();
            if(!night)MainActivity.savedOnWatch();
            savePower("Recording finished");
            if(night && active==this){
                beginSync();
                if(wifi!=null)wifi.emit(now(),0,0);
            }
        });
        recording=null;
    }

    void fail(String error) { if(scheduled)NightSchedule.warn(this,error);finish(error); }
    void finish(String note) {
        finish(note.isEmpty()?Outcome.IDLE:Outcome.ERROR,note);
    }
    private void finish(Outcome outcome,String note){
        result=new Result(outcome,note);
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }
    private void endSleepSignal(){
        if(sleepSignal!=null){sleepSignal.stop();sleepSignal=null;}
    }
    private void release() {
        endSleepSignal();
        cancelCheck();
        if (active == this) active = null;
        MainActivity.stateChanged();
        main.removeCallbacksAndMessages(null);
        if(trial!=null){trial.close();trial=null;}
        if(test!=null){test.close();test=null;}
        if(stats!=null){
            stats.stop();
            stats.disconnect();
            if(written)savePower("Recording finished");
        }
        holdCpu(false);
        if(monitoring){unregisterReceiver(powerChanges);monitoring=false;}
        if(draining!=null){
            draining.interruptNight();
            draining.stop(null);
            draining=null;
        }
        // Normal stops have already detached the recording in stopSession().
        if (recording != null) {
            recording.interruptNight();
            recording.stop(null);
            savePower(power.low()?"Interrupted · battery cutoff":"Interrupted");
            recording=null;
        }
        if(Look.toPhone(this)&&(collect||syncOnly)&&(!written||!WifiLink.drained(getDir("outbox",MODE_PRIVATE)))){
            try{
                if(power.low())RecoveryJob.whenCharging(this);
                else RecoveryJob.schedule(this);
            }catch(RuntimeException ignored){ /* Keep pending parts for the next exchange. */ }
        }else if(nightPower!=null && (!written || !WifiLink.drained(getDir("outbox",MODE_PRIVATE)))){
            try{RecoveryJob.whenCharging(this);}
            catch(RuntimeException ignored){ /* The next sync still owns the files. */ }
        }
        if(optimizedNight && DayPulseService.active!=null && !power.low())
            DayPulseService.active.reconnected();
        nightPower=null;
        if(wristCheck!=null){sensors.unregisterListener(wristCheck);wristCheck=null;}
        if (sensors != null) sensors.unregisterListener(this);
        if (wifi != null) { wifi.close(); wifi = null; }
        if (link != null) { link.close(); link = null; }
    }
    @Override public void onDestroy() { release(); super.onDestroy(); }
}
