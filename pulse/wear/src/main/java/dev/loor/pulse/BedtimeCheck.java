package dev.loor.pulse;

import android.hardware.*;
import android.os.*;

/** Brief foreground check. Never starts heart, temperature, storage or networking by itself. */
final class BedtimeCheck implements SensorEventListener {
    private final SensorManager sensors;
    private final PowerManager.WakeLock wake;
    private final NightMotion cues=new NightMotion();
    BedtimeCheck(PulseService service){
        sensors=service.getSystemService(SensorManager.class);
        wake=service.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"WorkoutPulse:Bedtime");
    }
    void begin(){
        wake.acquire(12000);
        for(int type:new int[]{Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT,Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_LIGHT}){
            Sensor sensor=sensors.getDefaultSensor(type);
            if(sensor!=null)sensors.registerListener(this,sensor,100000,0);
        }
    }
    public void onAccuracyChanged(Sensor s,int accuracy){}
    public void onSensorChanged(SensorEvent e){
        switch(e.sensor.getType()){
            case Sensor.TYPE_LIGHT -> cues.lux=e.values[0];
            case Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT -> cues.worn=(int)e.values[0];
            case Sensor.TYPE_ACCELEROMETER -> cues.motion(e.timestamp/1000000,e.values[0],e.values[1],e.values[2],false);
        }
    }
    void close(){
        sensors.unregisterListener(this);
        if(wake.isHeld())wake.release();
    }
    boolean shouldStart(PulseService service){
        long now=System.currentTimeMillis();
        NightWindow w=NightSchedule.window();
        var prefs=NightSchedule.prefs(service);
        var battery=service.getSystemService(BatteryManager.class);
        int level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if(!NightSchedule.enabled(service)||!NightSchedule.ready(service)||!w.canStart(now)
            ||prefs.getLong("handled",0)==w.start()||battery.isCharging()||level>=0&&level<=15||DirectActivity.busy)return false;
        boolean start=cues.start(now,w.fallback(),prefs.getLong("quiet",0));
        prefs.edit().putLong("quiet",cues.quiet()?now:0).apply();
        return start;
    }
}
