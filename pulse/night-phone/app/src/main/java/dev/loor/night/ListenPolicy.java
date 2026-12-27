package dev.loor.night;

import android.content.*;
import android.os.BatteryManager;

/** The saved preference is never permission to start the microphone. */
final class ListenPolicy {
    private static final String MODE="macAudioMode", DAYS="macAudioDays";
    final int mode, days;

    ListenPolicy(int requested,int retention){
        boolean valid=retention==1||retention==7||retention==30;
        days=valid?retention:7;
        mode=valid&&(requested==1||requested==2)?requested:0;
    }

    static ListenPolicy load(SharedPreferences prefs){
        var values=prefs.getAll();
        Object mode=values.get(MODE), days=values.get(DAYS);
        return new ListenPolicy(mode instanceof Integer?(int)mode:0,days instanceof Integer?(int)days:0);
    }

    void save(SharedPreferences prefs){
        prefs.edit().putInt(MODE,mode).putInt(DAYS,days).apply();
    }

    static boolean lowBattery(int level,int scale,int plugged,int status){
        boolean charging=plugged>0&&(status==BatteryManager.BATTERY_STATUS_CHARGING
                                     ||status==BatteryManager.BATTERY_STATUS_FULL);
        return !charging&&level>=0&&scale>0&&100L*level<=15L*scale;
    }

    static boolean lowBattery(Intent state){
        return state!=null&&lowBattery(state.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),
            state.getIntExtra(BatteryManager.EXTRA_SCALE,100),
            state.getIntExtra(BatteryManager.EXTRA_PLUGGED,0),
            state.getIntExtra(BatteryManager.EXTRA_STATUS,BatteryManager.BATTERY_STATUS_UNKNOWN));
    }

    static boolean lowBattery(Context context){
        return lowBattery(context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
    }
}
