package dev.loor.pulse;

import android.content.*;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.Display;

/** One foreground trial only. Never arm via persisted preferences or a schedule. */
final class OpticalTrial implements DisplayManager.DisplayListener {
    static final String PERMISSION=Build.VERSION.SDK_INT<36?"android.permission.BODY_SENSORS":
        "com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA";
    static boolean allowed(Context c){
        return BuildConfig.HAS_SAMSUNG&&NightSchedule.paired(c)&&NightSchedule.allowed(c,NightSchedule.HEART)
            &&NightSchedule.allowed(c,PERMISSION)&&!c.getSystemService(BatteryManager.class).isCharging();
    }
    static void start(Context c){start(c,false);}
    static void start(Context c,boolean validation){
        c.startForegroundService(new Intent(c,PulseService.class).putExtra("wifi",true)
            .putExtra("record",true).putExtra("night",true).putExtra("opticalTrial",true).putExtra("validation",validation));
    }
    private final PulseService owner;
    private final DisplayManager displays;
    private final BatteryManager battery;
    private long since,start,previous;
    private int charge,pulses;
    int phase;
    final boolean validation;
    OpticalTrial(PulseService service,boolean validation){
        this.validation=validation;
        owner=service;
        displays=service.getSystemService(DisplayManager.class);
        battery=service.getSystemService(BatteryManager.class);
        if(!validation)displays.registerDisplayListener(this,new Handler(Looper.getMainLooper()));
    }
    private boolean dark(){return displays.getDisplay(Display.DEFAULT_DISPLAY).getState()==Display.STATE_OFF;}
    private void reset(){since=start=0;pulses=0;}
    public void onDisplayChanged(int id){if(id==Display.DEFAULT_DISPLAY&&!dark())reset();}
    public void onDisplayAdded(int id){}
    public void onDisplayRemoved(int id){}
    private int counter(){return battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);}
    boolean tick(long t){
        if(t-owner.start>=20*60000L||battery.isCharging()||owner.wifi!=null)return true;
        if(validation)return owner.recording.elapsedMs()>=BreathClock.END;
        long gap=t-previous;previous=t;
        if(!dark()||gap>5000){reset();return false;}
        if(since==0)since=t;
        if(t-since<45000)return false;
        if(start==0){
            if(owner.signal.current(t)<=0)return false;
            start=t;charge=counter();
        }
        if(owner.signal.current(t)>0)pulses++;
        if(t-start<300000)return false;
        owner.recording.trialWindow(phase,t-start,charge,counter(),pulses);
        if(phase==1)return true;
        phase=1;reset();owner.recording.beats.startOptical();
        return false;
    }
    void close(){if(!validation)displays.unregisterDisplayListener(this);}
}
