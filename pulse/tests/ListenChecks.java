package dev.loor.night;

import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.*;
import static android.os.BatteryManager.*;
import static dev.loor.night.ListenPolicy.lowBattery;

/** Run on the host with the Android SDK android.jar on the classpath. */
public class ListenChecks {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static SharedPreferences controls(Map<String,Object> disk){
        var loader=ListenChecks.class.getClassLoader();
        Map<String,Object> staged=new HashMap<>();
        var editor=Proxy.newProxyInstance(loader,new Class[]{SharedPreferences.Editor.class},(p,m,a)->{
            switch(m.getName()){
                case "putInt":staged.put((String)a[0],a[1]);return p;
                case "apply":disk.putAll(staged);staged.clear();return null;
                default:throw new AssertionError(m.getName());
            }
        });
        return (SharedPreferences)Proxy.newProxyInstance(loader,new Class[]{SharedPreferences.class},(p,m,a)->{
            switch(m.getName()){
                case "getAll":return new HashMap<>(disk);
                case "edit":return editor;
                default:throw new AssertionError(m.getName());
            }
        });
    }
    public static void main(String[] args){
        Map<String,Object> disk=new HashMap<>();
        disk.put("together",true);
        var legacy=ListenPolicy.load(controls(disk));
        check(legacy.mode==0&&legacy.days==7);
        for(int mode:new int[]{1,2,0})for(int days:new int[]{1,7,30}){
            new ListenPolicy(mode,days).save(controls(disk));
            var next=ListenPolicy.load(controls(disk));
            check(next.mode==mode&&next.days==days&&Boolean.TRUE.equals(disk.get("together")));
        }
        disk.put("macAudioDays", "invalid");
        disk.put("macAudioMode", 2);
        check(ListenPolicy.load(controls(disk)).mode==0);
        check(new ListenPolicy(4,30).mode==0);
        check(new ListenPolicy(1,365).mode==0);
        for(int level:new int[]{0,12,15,16,80,100}){
            for(int plug:new int[]{BATTERY_PLUGGED_AC,BATTERY_PLUGGED_USB,BATTERY_PLUGGED_WIRELESS}){
                check(!lowBattery(level,100,plug,BATTERY_STATUS_CHARGING));
                check(lowBattery(level,100,plug,BATTERY_STATUS_NOT_CHARGING)==(level<=15));
                check(lowBattery(level,100,plug,BATTERY_STATUS_DISCHARGING)==(level<=15));
            }
            check(lowBattery(level,100,0,BATTERY_STATUS_CHARGING)==(level<=15));
            check(lowBattery(level,100,0,BATTERY_STATUS_DISCHARGING)==(level<=15));
        }
        check(lowBattery(3,20,0,BATTERY_STATUS_DISCHARGING));
        check(!lowBattery(-1,100,0,BATTERY_STATUS_UNKNOWN));
        System.out.println("Preference restore, invalid settings, charger types and cutoff transitions passed");
    }
}
