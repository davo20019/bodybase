package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;

public final class NightSettings extends Activity {
    private Look.Menu menu;
    private enum Page { SLEEP, MORE, ADVANCED, BREATHING, TEST, POWER, DETAILS }
    private Page page=Page.SLEEP;
    private void navigate(Page next){
        page=next;
        show(false);
    }
    @Override public void onBackPressed(){
        if(page==Page.SLEEP)super.onBackPressed();else navigate(Page.SLEEP);
    }
    private void label(String words){menu.body(words);}
    private Runnable idle(Runnable action){
        return ()->{if(PulseService.active==null&&!DirectActivity.busy)action.run();else show();};
    }
    private void button(String title,Runnable action){menu.button(title,false,idle(action));}
    private Button key(String title,Runnable action){return menu.key(title,false,idle(action));}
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
    private void trial(boolean breathing){
        menu.fixed();
        menu.title(breathing?"Breathing check":"Sensor test");
        label(breathing?"Count breaths · 2 × 1 min\nNo audio recorded.":"12 min · Waking restarts the phase.");
        String missing=!NightSchedule.allowed(this,NightSchedule.HEART)?NightSchedule.HEART:
            !NightSchedule.allowed(this,OpticalTrial.PERMISSION)?OpticalTrial.PERMISSION:null;
        if(missing!=null)menu.alert(missing.equals(NightSchedule.HEART)?"Heart rate access":"Light sensor access");
        menu.pair(missing!=null?"Allow":"Start",idle(()->{
            if(missing!=null){ask(missing);return;}
            if(!OpticalTrial.allowed(this)){
                Toast.makeText(this,"Check pairing and remove charger",Toast.LENGTH_LONG).show();return;
            }
            try{
                OpticalTrial.start(this,breathing);
                if(breathing)startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            }catch(RuntimeException e){Toast.makeText(this,"Open BodyReadout to retry",Toast.LENGTH_LONG).show();}
        }),"Back",()->navigate(Page.ADVANCED));
    }
    private void show(){show(true);}
    private void show(boolean preserveScroll){
        menu.clear(preserveScroll);
        if(PulseService.active!=null||DirectActivity.busy){
            label("Finish recording before changing these.");return;
        }
        if(page==Page.BREATHING||page==Page.TEST){trial(page==Page.BREATHING);return;}
        var p=NightSchedule.prefs(this);
        if(page==Page.POWER||page==Page.DETAILS){
            menu.title("Last night’s battery");
            long stamp=p.getLong("powerAt",0);
            label(Instant.ofEpochMilli(stamp).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("MMM d · h:mm a")));
            String report=p.getString("powerReport","");
            if(page==Page.DETAILS)label(report);
            else{
                label(p.getString("powerSummary",report.split("\n",2)[0]));
                button("Details",()->navigate(Page.DETAILS));
            }
            button("Back",()->navigate(Page.SLEEP));
            return;
        }
        menu.fixed();
        if(page==Page.ADVANCED){
            menu.grid(key("Sensor checks",()->startActivity(new Intent(this,DirectActivity.class).putExtra("advanced",true))),
                key("Breathing check",()->navigate(Page.BREATHING)),key("Sensor test",()->navigate(Page.TEST)),
                key("Back",()->navigate(Page.MORE)));
            return;
        }
        if(page==Page.MORE){
            var cues=key("Left cues",()->startActivity(new Intent(this,PositionSettings.class)));
            cues.setContentDescription("Left-side cues");
            var battery=key("Battery",()->navigate(Page.POWER));
            battery.setEnabled(p.contains("powerReport"));
            var done=key("Done",this::finish);
            if(BuildConfig.HAS_SAMSUNG){
                boolean beats=p.getBoolean("ibi",false),skin=p.getBoolean("skin",false);
                var night=key("Beats\n"+(beats?"On":"Off"),()->{p.edit().putBoolean("ibi",!beats).apply();show();});
                night.setContentDescription("Night beats "+(beats?"on":"off"));
                var temp=key("Temp\n"+(skin?"On":"Off"),()->{p.edit().putBoolean("skin",!skin).apply();navigate(Page.SLEEP);});
                temp.setContentDescription("Temperature "+(skin?"on":"off"));
                var advanced=key("Advanced",()->navigate(Page.ADVANCED));
                for(var k:new Button[]{cues,battery,night,temp,advanced})k.setTextSize(10);
                menu.grid(cues,battery,night,temp,advanced,done);
            }else menu.grid(cues,battery,key("Back",()->navigate(Page.SLEEP)),done);
            return;
        }
        boolean enabled=NightSchedule.enabled(this),paired=NightSchedule.paired(this);
        boolean ready=enabled&&NightSchedule.ready(this);
        if(enabled){
            if(ready&&(!p.getBoolean("wasReady",false)||p.getLong("next",0)<=System.currentTimeMillis()))NightSchedule.plan(this,true);
            p.edit().putBoolean("wasReady",ready).apply();
        }
        long next=p.getLong("next",0);
        menu.cap(enabled?"Auto sleep":"Sleep · Auto off",Look.INK);
        if(!paired)menu.alert("Pair phone or Mac");
        else if(p.contains("scheduleIssue")&&enabled)menu.alert(p.getString("scheduleIssue",""));
        else if(ready&&next>0)menu.cap("Next · "+Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE h:mm a")),Look.GLASS);
        else menu.body("Nightly · 10 PM");
        String missing=null;
        if(paired&&!NightSchedule.allowed(this,NightSchedule.HEART))missing=NightSchedule.HEART;
        else if(enabled&&paired){
            if(!NightSchedule.allowed(this,NightSchedule.BACKGROUND))missing=NightSchedule.BACKGROUND;
            else if(BuildConfig.HAS_SAMSUNG&&p.getBoolean("skin",false)&&!NightSchedule.allowed(this,NightSchedule.SKIN))missing=NightSchedule.SKIN;
            else if(!NightSchedule.exact(this))missing=Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM;
            else if(!NightSchedule.allowed(this,"android.permission.POST_NOTIFICATIONS"))missing="android.permission.POST_NOTIFICATIONS";
        }
        final String permission=missing;
        if(missing!=null)menu.cap("Allow "+(missing.equals(NightSchedule.HEART)?"heart rate":
            missing.equals(NightSchedule.BACKGROUND)?"background":missing.equals(NightSchedule.SKIN)?"temperature":
            missing.equals(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)?"alarms":"alerts"),Look.WARN);
        var record=menu.pair(missing==null?"Record":"Allow",idle(()->{
            if(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM.equals(permission)){settings(permission);return;}
            if(permission!=null){ask(permission);return;}
            try{
                startForegroundService(new Intent(this,PulseService.class)
                    .putExtra("wifi",true).putExtra("record",true).putExtra("night",true));
                startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                finish();
            }catch(RuntimeException e){Toast.makeText(this,"Couldn’t start sleep recording",Toast.LENGTH_SHORT).show();}
        }),enabled?"Stop auto":"Auto",idle(()->{NightSchedule.configure(this,!enabled);show();}));
        record.setEnabled(paired);
        menu.row(60,key("More",()->navigate(Page.MORE)));
    }
}
