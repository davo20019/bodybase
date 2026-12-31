package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

/** A rolling, phone-only view. No oxygen sync, Mac pairing or background grant needed. */
public final class DayPulseActivity extends Activity {
    private NightUi u;
    private LinearLayout report,options;
    private int generation;
    private static final int NOTIFY=3;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        var root=u.stack(false);u.insets(root);
        u.topBar(root,"Heart rate",u.iconButton(R.drawable.ic_refresh,ACCENT,"Refresh",this::load),null);
        var scroll=new ScrollView(this);
        var body=u.stack(false);u.pad(body,20,16);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        report=u.stack(false);body.addView(report,u.full(0));
        options=u.stack(false);body.addView(options,u.full(0));
        u.note(body,"Can’t detect irregular rhythms.",16);
        setContentView(root);
    }
    @Override public void onResume(){super.onResume();load();}
    @Override public void onPause(){generation++;super.onPause();}
    private void message(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void load(){
        int ticket=++generation;
        report.removeAllViews();
        reminders();
        u.note(report,"Loading…",16);
        new DayPulseReader(this,day->{
            if(ticket!=generation||isFinishing()||isDestroyed())return;
            report.removeAllViews();
            if(day==null){
                u.note(report,"Couldn’t read your heart rate. Try refreshing.",16);
                return;
            }
            DayPulseJob.recovered(this,day);
            if(day.covered==0){
                u.heading(report,"Nothing in the last 24 hours",false);
                u.note(report,"On your watch, open BodyReadout → All-day pulse → Turn on.",8);
                connection();
                return;
            }
            show(day);
        }).read();
    }
    private void show(DayPulse day){
        var card=u.group(report,16);u.pad(card,16,16);
        var value=u.text("",32,INK,true);card.addView(value,u.full(0));
        var when=u.text("",BODY,SOFT,true);card.addView(when,u.full(3));
        Runnable now=()->{
            u.set(value,day.latestBpm+" bpm");
            u.set(when,Latest.when(this,day.latest));when.setTextColor(day.stale()?WARN:SOFT);
        };
        now.run();
        var chart=new DayPulseChart(u,day,minute->{
            if(minute<0){now.run();return;}
            u.set(value,day.bpm(minute)+" bpm");when.setTextColor(SOFT);
            u.set(when,Latest.when(this,day.start+minute*DayPulse.MINUTE)
                +(Latest.when(this,day.start+minute*DayPulse.MINUTE).contains(", ")?"":", "+clock(day.start+minute*DayPulse.MINUTE)));
        });
        var place=u.size(-1,u.dp(220));place.topMargin=u.dp(16);card.addView(chart,place);
        card.addView(u.text("Low "+day.low+"  ·  High "+day.high,BODY,INK,true),u.full(12));
        if(day.stale()){u.note(report,"Nothing new for 2 hours.",12).setTextColor(WARN);connection();}
    }
    private String clock(long at){return android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(at));}
    private void connection(){
        u.row(u.group(report,12),R.drawable.ic_watch,ACCENT,"Watch connection","",v->PhoneHost.openWatch(this))
            .state(PhoneHost.watchReady()?"On":"Off",PhoneHost.watchReady()?ACCENT:WARN);
    }
    private void reminders(){
        options.removeAllViews();
        boolean on=DayPulseJob.enabled(this);
        var group=u.group(options,16);
        u.toggleRow(group,R.drawable.ic_clock,"Remind me if my watch stops syncing",on?"After 2 hours without data":"",on,(v,now)->{
            if(now)enable();else{DayPulseJob.disable(this);reminders();}
        });
        if(on&&!DayPulseJob.notifications(this)){
            u.row(group,R.drawable.ic_sliders,ACCENT,"Notification settings","Notifications are off",v->
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())));
        }
    }
    private void enable(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},NOTIFY);
        }else if(!DayPulseJob.enable(this))message("Check notification permissions to enable reminders.");
        reminders();
    }
    @Override public void onRequestPermissionsResult(int id,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(id,permissions,grants);
        if(grants.length==0||grants[0]!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            message("Allow notifications in Android Settings.");
            reminders();
        }else if(id==NOTIFY)enable();
        else load();
    }
}
