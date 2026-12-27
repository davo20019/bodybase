package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;

public final class NightSettings extends Activity {
    private Look.Menu menu;
    private void label(String words){menu.body(words);}
    private void button(String title,Runnable action){button(title,false,action);}
    private void button(String title,boolean primary,Runnable action){
        menu.button(title,primary,()->{if(PulseService.active==null&&!DirectActivity.busy)action.run();else show();});
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);menu=new Look.Menu(this);setContentView(menu.scroll);
    }
    @Override public void onResume(){super.onResume();show();}
    @Override public void onRequestPermissionsResult(int n,String[] p,int[] g){super.onRequestPermissionsResult(n,p,g);show();}
    private void settings(String action){
        try{startActivity(new Intent(action,Uri.parse("package:"+getPackageName())));}
        catch(RuntimeException e){Toast.makeText(this,"Open Settings → Apps → BodyReadout",Toast.LENGTH_LONG).show();}
    }
    private void ask(String permission){
        String key="asked."+permission;
        var p=NightSchedule.prefs(this);
        if(p.getBoolean(key,false)&&!shouldShowRequestPermissionRationale(permission)){
            settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);return;
        }
        p.edit().putBoolean(key,true).apply();
        requestPermissions(new String[]{permission},9);
    }
    private void breathing(){
        menu.clear();
        menu.title("Breathing check");
        label("Rest your arm. After a 10-second countdown, count your breaths for one minute, then again for a second minute.");
        if(!NightSchedule.allowed(this,NightSchedule.HEART))
            button("Allow heart rate",()->ask(NightSchedule.HEART));
        else if(!NightSchedule.allowed(this,OpticalTrial.PERMISSION))
            button("Allow light sensor",()->ask(OpticalTrial.PERMISSION));
        else button("Start",()->{
            if(!OpticalTrial.allowed(this)){
                Toast.makeText(this,"Pair Mac and remove charger",Toast.LENGTH_LONG).show();return;
            }
            try{
                OpticalTrial.start(this,true);
                startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            }catch(RuntimeException e){Toast.makeText(this,"Open BodyReadout to retry",Toast.LENGTH_LONG).show();}
        });
        label("Type both counts on your Mac, under Recordings. No microphone is used.");
        button("Back",this::show);
    }
    private void show(){
        menu.clear();
        menu.title("Sleep settings");
        if(PulseService.active!=null||DirectActivity.busy){
            label("Finish recording before changing these.");return;
        }
        var p=NightSchedule.prefs(this);
        boolean enabled=NightSchedule.enabled(this);
        if(!enabled){
            label("Record every night by itself: heart rate"+(BuildConfig.HAS_SAMSUNG?", skin temperature and movement.":" and movement."));
            button("Turn on every night",true,()->{NightSchedule.configure(this,true);show();});
        }else{
            if(!NightSchedule.paired(this))menu.alert("Connect your Mac first");
            if(!NightSchedule.allowed(this,NightSchedule.HEART))button("Allow heart rate",()->ask(NightSchedule.HEART));
            if(BuildConfig.HAS_SAMSUNG&&!NightSchedule.allowed(this,NightSchedule.SKIN))button("Allow temperature",()->ask(NightSchedule.SKIN));
            if(!NightSchedule.allowed(this,NightSchedule.BACKGROUND))button("Allow background",()->ask(NightSchedule.BACKGROUND));
            if(!NightSchedule.exact(this))button("Allow alarms",()->settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
            boolean ready=NightSchedule.ready(this);
            if(ready&&(!p.getBoolean("wasReady",false)||p.getLong("next",0)<=System.currentTimeMillis()))NightSchedule.plan(this,true);
            p.edit().putBoolean("wasReady",ready).apply();
            long next=p.getLong("next",0);
            boolean all=ready&&next>0&&(!BuildConfig.HAS_SAMSUNG||NightSchedule.allowed(this,NightSchedule.SKIN)&&p.getBoolean("ibi",false)&&p.getBoolean("skin",false));
            if(all)menu.text("On every night",Look.GLASS,.07f,true);else menu.alert("Not finished yet");
            if(ready&&next>0)label("Next check: "+Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("EEE h:mm a")));
            if(BuildConfig.HAS_SAMSUNG&&(!p.getBoolean("ibi",false)||!p.getBoolean("skin",false)))
                button("Turn on sensors",()->{p.edit().putBoolean("ibi",true).putBoolean("skin",true).apply();show();});
            if(p.contains("scheduleIssue"))menu.alert(p.getString("scheduleIssue",""));
            if(!NightSchedule.allowed(this,"android.permission.POST_NOTIFICATIONS"))
                button("Allow alerts",()->ask("android.permission.POST_NOTIFICATIONS"));
            button("Turn off",()->{NightSchedule.configure(this,false);show();});
        }
        label("It looks for bedtime from 10 PM, and starts by 11 PM if you wear it. It stops after 6 AM once you are up, and always by 9 AM. No microphone.");
        if(BuildConfig.HAS_SAMSUNG)button("Breathing check",this::breathing);
        if(!BuildConfig.HAS_SAMSUNG){button("Done",this::finish);return;}
        menu.text("Sensor test",Look.INK,.07f,true);
        label("For testing only. Wear it snugly with the screen off for 12 minutes. The raw data goes to your Mac.");
        if(!NightSchedule.allowed(this,OpticalTrial.PERMISSION))
            button("Allow light sensor",()->ask(OpticalTrial.PERMISSION));
        else button("Start test",()->{
            if(!OpticalTrial.allowed(this)){
                Toast.makeText(this,"Pair Mac, allow pulse and remove charger",Toast.LENGTH_LONG).show();return;
            }
            OpticalTrial.start(this);finish();
        });
        button("Done",this::finish);
    }
}
