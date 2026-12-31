package dev.loor.pulse;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.Display;

/** One optional crossover of ordinary all-day uploads. No changes to sensor registration.
 * Main thread only. Save only the most recent aggregate diagnostic. */
final class SyncPower implements DisplayManager.DisplayListener {
    private static final String ORDER="BWWBWBBW";
    private final DayPulseService owner;
    private final BatteryManager battery;
    private final DisplayManager displays;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final StringBuilder rows=new StringBuilder();
    private boolean active,lit;
    private int index,charge;
    private long previous,armed;
    private char receipt='-';
    private String state="idle",ip;
    String host(){return ip;}
    boolean measuring(){return active;}
    private final Runnable expiry=()->end("expired");

    SyncPower(DayPulseService owner){
        this.owner=owner;
        battery=owner.getSystemService(BatteryManager.class);
        displays=owner.getSystemService(DisplayManager.class);
    }
    private boolean dark(){return displays.getDisplay(Display.DEFAULT_DISPLAY).getState()==Display.STATE_OFF;}
    private boolean suitable(){
        return !battery.isCharging()&&battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)>30
                &&PulseService.active==null&&!DirectActivity.busy&&Look.toPhone(owner)
                &&WifiLink.drained(owner.getDir("outbox",Context.MODE_PRIVATE));
    }
    boolean prepare(String address){
        if(active||!suitable()||address==null)return false;
        try{
            var host=android.net.InetAddresses.parseNumericAddress(address);
            if(!(host instanceof java.net.Inet4Address)||!host.isSiteLocalAddress())return false;
        }catch(IllegalArgumentException e){return false;}
        ip=address;
        state="checking";

        active=true;
        index=charge=0;
        previous=0;
        receipt='-';
        rows.setLength(0);
        armed=SystemClock.elapsedRealtime();
        displays.registerDisplayListener(this,main);
        main.postDelayed(expiry,165*60000L);
        save();
        return true;
    }
    void ready(){
        if(!active)return;
        state="settling";
        save();
        // Let the display and preflight settle before the initial transfer.
        main.postDelayed(this::startIfDark,60000);
    }
    private void startIfDark(){
        if(!active||previous!=0)return;
        if(!suitable()){end("interrupted");return;}
        if(dark())owner.sync();
        if(previous==0)main.postDelayed(this::startIfDark,15000);
    }
    public void onDisplayAdded(int id){}
    public void onDisplayRemoved(int id){}
    public void onDisplayChanged(int id){
        if(id==Display.DEFAULT_DISPLAY&&!dark())lit=true;
    }
    void end(String reason){
        if(!active)return;
        state=reason;
        ip=null;
        save();
        active=false;
        displays.unregisterDisplayListener(this);
        main.removeCallbacks(expiry);
    }
    private void save(){
        DayPulseService.prefs(owner).edit().putString("syncPower","syncPower="+state+" "+rows).apply();
    }
    String report(){
        return DayPulseService.prefs(owner).getString("syncPower","syncPower=idle");
    }
    // Sample immediately before each normal sync. The following interval includes
    // the connection, transfer and radio tail plus the same regular background work.
    char begin(){
        if(!active||state.equals("checking"))return '-';
        long now=SystemClock.elapsedRealtime();
        if(!suitable()||now-armed>165*60000L){end("interrupted");return '-';}
        if(previous==0&&(now-armed<45000||!dark()))return '-';
        int q=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        if(q<=0){end("counter_unavailable");return '-';}
        if(previous!=0){
            long dt=now-previous;
            if(receipt!=ORDER.charAt(index)||dt<890000||dt>1030000||q>charge){
                end("unmatched");return '-';
            }
            rows.append(receipt).append(',').append(dt).append(',').append(charge-q)
                .append(',').append(lit||!dark()?1:0).append(' ');
            if(++index==ORDER.length()){end("complete");return '-';}
        }
        lit=!dark();
        previous=now;
        charge=q;
        receipt='-';
        state="running";
        save();
        return ORDER.charAt(index);
    }
    void saved(char requested,char actual){
        if(!active||requested=='-')return;
        if(actual!=requested)end("fallback_or_failure");
        else{
            receipt=actual;
            state="received_"+actual;
            save();
        }
    }
}
