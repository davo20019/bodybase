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
    private LinearLayout list;
    private int width;
    private TextView label(String str,int color,float scale){
        TextView t=new TextView(this);t.setText(str);t.setTextColor(color);
        t.setGravity(Gravity.CENTER);t.setTextSize(0,width*scale);list.addView(t);return t;
    }
    private void button(String title,Runnable action){
        Button b=new Button(this);b.setAllCaps(false);b.setText(title);b.setTextSize(0,width*.056f);
        b.setTextColor(0xff062424);b.setPadding(3,2,3,2);
        var fill=new GradientDrawable();fill.setCornerRadius(width);fill.setColor(0xff80f0d2);b.setBackground(fill);
        var params=new LinearLayout.LayoutParams(-1,width/5);params.topMargin=width/36;list.addView(b,params);
        b.setOnClickListener(v->{if(PulseService.active==null&&!DirectActivity.busy)action.run();else show();});
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);width=getResources().getDisplayMetrics().widthPixels;
        var scroll=new ScrollView(this);list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(width/7,width/7,width/7,width/5);scroll.addView(list);setContentView(scroll);
    }
    @Override public void onResume(){super.onResume();show();}
    @Override public void onRequestPermissionsResult(int n,String[] p,int[] g){super.onRequestPermissionsResult(n,p,g);show();}
    private void settings(String action){
        try{startActivity(new Intent(action,Uri.parse("package:"+getPackageName())));}
        catch(RuntimeException e){Toast.makeText(this,"Open Settings → Apps → Workout Pulse",Toast.LENGTH_LONG).show();}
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
        list.removeAllViews();
        ((ScrollView)list.getParent()).scrollTo(0,0);
        label("Breathing check",0xff83edce,.074f);
        label("Rest your arm. Count breaths separately for each minute after the 10 s countdown.",0xffffffff,.053f);
        if(!NightSchedule.allowed(this,NightSchedule.HEART))
            button("Allow heart rate",()->ask(NightSchedule.HEART));
        else if(!NightSchedule.allowed(this,OpticalTrial.PERMISSION))
            button("Allow optical",()->ask(OpticalTrial.PERMISSION));
        else button("Start 2 min",()->{
            if(!OpticalTrial.allowed(this)){
                Toast.makeText(this,"Pair Mac and remove charger",Toast.LENGTH_LONG).show();return;
            }
            try{
                OpticalTrial.start(this,true);
                startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            }catch(RuntimeException e){Toast.makeText(this,"Open Workout Pulse to retry",Toast.LENGTH_LONG).show();}
        });
        label("Enter both counts on your Mac under Recordings. No microphone.",0xffc2d7e0,.049f);
        button("Back",this::show);
    }
    private void show(){
        list.removeAllViews();
        label("Night setup",0xff83edce,.078f);
        if(PulseService.active!=null||DirectActivity.busy){
            label("Finish recording before making changes.",0xffffffff,.055f);return;
        }
        var p=NightSchedule.prefs(this);
        boolean enabled=NightSchedule.enabled(this);
        if(BuildConfig.HAS_SAMSUNG)button("Breathing check",this::breathing);
        label("Smart Night · Watch only",0xffffffff,.062f);
        if(!enabled){
            label(!BuildConfig.HAS_SAMSUNG?"Collect heart rate and motion. Samsung sensors require the SDK build.":"Collect wrist temperature, beat intervals and motion for breathing estimates.",0xffc2d7e0,.050f);
            button("Enable nightly",()->{NightSchedule.configure(this,true);show();});
        }else{
            if(!NightSchedule.paired(this))label("Pair Mac first",0xffffc987,.056f);
            if(!NightSchedule.allowed(this,NightSchedule.HEART))button("Allow heart rate",()->ask(NightSchedule.HEART));
            if(BuildConfig.HAS_SAMSUNG&&!NightSchedule.allowed(this,NightSchedule.SKIN))button("Allow temperature",()->ask(NightSchedule.SKIN));
            if(!NightSchedule.allowed(this,NightSchedule.BACKGROUND))button("Allow background",()->ask(NightSchedule.BACKGROUND));
            if(!NightSchedule.exact(this))button("Allow alarms",()->settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
            boolean ready=NightSchedule.ready(this);
            if(ready&&(!p.getBoolean("wasReady",false)||p.getLong("next",0)<=System.currentTimeMillis()))NightSchedule.plan(this,true);
            p.edit().putBoolean("wasReady",ready).apply();
            long next=p.getLong("next",0);
            boolean all=ready&&next>0&&(!BuildConfig.HAS_SAMSUNG||NightSchedule.allowed(this,NightSchedule.SKIN)&&p.getBoolean("ibi",false)&&p.getBoolean("skin",false));
            label(all?"Scheduled":"Setup incomplete",all?0xff83edce:0xffffc987,.06f);
            if(ready&&next>0)label("Next check · "+Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("EEE h:mm a")),0xffc2d7e0,.05f);
            if(BuildConfig.HAS_SAMSUNG&&(!p.getBoolean("ibi",false)||!p.getBoolean("skin",false)))
                button("Enable sensors",()->{p.edit().putBoolean("ibi",true).putBoolean("skin",true).apply();show();});
            if(p.contains("scheduleIssue"))label(p.getString("scheduleIssue",""),0xffffc987,.05f);
            if(!NightSchedule.allowed(this,"android.permission.POST_NOTIFICATIONS"))
                button("Allow alerts",()->ask("android.permission.POST_NOTIFICATIONS"));
            button("Disable schedule",()->{NightSchedule.configure(this,false);show();});
        }
        label("Bedtime checks start at 10 PM. Night starts after two quiet, dark checks or from 11 PM when worn. After 6 AM, activity or six unlocked Pixel minutes with wrist movement can end Night. Overnight manual starts also stop by 9 AM when enabled. No microphone.",0xffc2d7e0,.049f);
        if(!BuildConfig.HAS_SAMSUNG){button("Done",this::finish);return;}
        label("Green PPG · test only",0xff83edce,.058f);
        label("Wear snugly with screen off for 12 minutes. Two 5-minute battery checks. Raw samples sync to Mac. Overnight PPG stays off.",0xffc2d7e0,.048f);
        if(!NightSchedule.allowed(this,OpticalTrial.PERMISSION))
            button("Allow optical",()->ask(OpticalTrial.PERMISSION));
        else button("Start PPG test",()->{
            if(!OpticalTrial.allowed(this)){
                Toast.makeText(this,"Pair Mac, allow pulse and remove charger",Toast.LENGTH_LONG).show();return;
            }
            OpticalTrial.start(this);finish();
        });
        button("Done",this::finish);
    }
}
