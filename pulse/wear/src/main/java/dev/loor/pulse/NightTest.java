package dev.loor.pulse;

import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.Display;

/** A single explicitly armed benchmark. All measurement uses local elapsed time.
 * Values in the report are aggregate counters only. No radio is requested. */
final class NightTest implements DisplayManager.DisplayListener {
    private final PulseService owner;
    private final DisplayManager displays;
    private final BatteryManager battery;
    private long since, start, previous, beats, lastEvent;
    private int charge, level, initialIntervals;
    private boolean done;
    private String results="";
    private static final long SETTLE=30_000, WINDOW=300_000;
    // SM-L505U, dumpsys batterystats on this unit, Dec 25.
    private static final int FULL_UAH=286000;
    NightTest(PulseService service){
        owner=service;
        displays=service.getSystemService(DisplayManager.class);
        battery=service.getSystemService(BatteryManager.class);
        displays.registerDisplayListener(this,new Handler(Looper.getMainLooper()));
    }
    private boolean dark(){return displays.getDisplay(Display.DEFAULT_DISPLAY).getState()==Display.STATE_OFF;}
    private void reset(){since=start=beats=0;}
    @Override public void onDisplayChanged(int id){if(id==Display.DEFAULT_DISPLAY && !dark())reset();}
    @Override public void onDisplayAdded(int id){}
    @Override public void onDisplayRemoved(int id){}
    private int get(int prop){return battery.getIntProperty(prop);}
    void tick(long t){
        if(done)return;
        long gap=t-previous;
        previous=t;
        if(!dark()||battery.isCharging()||owner.wifi!=null||gap>5000){reset();return;}
        if(since==0)since=t;
        if(t-since<SETTLE)return;
        if(start==0){
            if(owner.signal.current(t)<=0)return;
            charge=get(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
            level=get(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            initialIntervals=owner.recording.beats==null?0:owner.recording.beats.good;
            lastEvent=owner.eventCount();
            start=t;
        }
        if(owner.signal.current(t)>0)beats++;
        if(t-start<WINDOW)return;
        int end=get(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        int finalLevel=get(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        double rate=(charge-end)*360000000.0/((t-start)*FULL_UAH);
        boolean raw=owner.recording.hasRaw();
        boolean valid=charge>0 && end>0 && charge>end && beats>=240;
        int intervals=owner.recording.beats==null?0:owner.recording.beats.good-initialIntervals;
        results+=" [ibi="+intervals+" raw="+raw+" elapsedMs="+(t-start)+" chargeUah="+charge+".."+end+
            " level="+level+".."+finalLevel+" events="+(owner.eventCount()-lastEvent)+
            " usableTicks="+beats+" valid="+valid+" percentPerHour="+Math.round(rate*100)/100.0+"]";
        // Benchmarks are observational. Never stop tracking or change sensor preferences.
        done=true;
        owner.getSharedPreferences("night",0).edit().putString("result",results).apply();
    }
    String report(){return results+" finished="+done+" elapsedMs="+(start==0||done?0:PulseService.now()-start);}
    void close(){displays.unregisterDisplayListener(this);}
}
