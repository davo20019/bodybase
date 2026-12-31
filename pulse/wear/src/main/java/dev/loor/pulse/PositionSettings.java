package dev.loor.pulse;

import android.app.Activity;
import android.hardware.*;
import android.os.*;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import static dev.loor.pulse.SleepPosition.*;

/** Learn poses in bed with the watch in its normal overnight orientation. */
public final class PositionSettings extends Activity implements SensorEventListener {
    private Look.Menu menu;
    private SensorManager manager;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final SleepPosition.Window samples=new SleepPosition.Window();
    private Pose teaching;
    private int slot;
    private long begin;
    private TextView progress;
    private final Runnable update=new Runnable(){
        @Override public void run(){
            if(teaching==null)return;
            long left=begin-SystemClock.elapsedRealtime();
            if(left < -12000){finishLesson("Couldn’t get a steady reading. Try again.");return;}
            menu.progress((left+5000)/17000f);
            progress.setText(left>0?"Settle in · "+((left+999)/1000)+" s":left> -5000?"Still · "+((left+5999)/1000)+" s":"Checking…");
            main.postDelayed(this,300);
        }
    };
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        manager=getSystemService(SensorManager.class);
        menu=new Look.Menu(this);
        setContentView(menu.scroll);
    }
    @Override public void onResume(){super.onResume();show(null);}
    @Override public void onPause(){stopSampling();super.onPause();}
    @Override public void onBackPressed(){
        if(teaching!=null)finishLesson(null);else super.onBackPressed();
    }
    private void show(String note){
        menu.clear();
        menu.fixed();
        if(note!=null){
            menu.body(note);
            menu.single("Done",true,()->show(null));
            return;
        }
        if(PulseService.active!=null||DirectActivity.busy){
            menu.body("Finish recording before teaching poses.");
            menu.button("Done",false,this::finish);
            return;
        }
        boolean ready=SideReminder.load(this).ready();
        String status=switch(SideReminder.mode(this)){
            case LEARN -> "Silent learning";
            case CUES -> "Gentle cues";
            case OFF -> "Tracking off";
        };
        menu.line(ready?status:"Teach 3 poses",Look.GLASS,12);
        if(ready)menu.row(64,menu.key("Mode",false,this::modes));
        else menu.body("Start with left, back and right for silent learning.");
        var check=menu.key("Check",false,this::checkPose);
        check.setEnabled(ready);
        menu.row(62,menu.key("Teach",true,()->poses(false)),check);
        menu.row(56,menu.key("More",false,this::more));
    }
    private void modes(){
        menu.clear();menu.fixed();
        menu.cap("During sleep",Look.INK);
        menu.body("Silent learning previews cues without tapping.");
        menu.grid(menu.key("Silent",false,()->changeMode(Mode.LEARN)),
            menu.key("Cues",false,()->changeMode(Mode.CUES)),
            menu.key("Off",false,()->changeMode(Mode.OFF)),menu.key("Back",false,()->show(null)));
    }
    private void more(){
        menu.clear();menu.fixed();
        var prefs=SideReminder.prefs(this);
        var last=menu.key("Report",false,this::report);
        last.setEnabled(prefs.contains("last"));
        menu.grid(last,menu.key("Buzz",false,()->{
            if(!SideReminder.tick(this))Toast.makeText(this,"Vibration unavailable",Toast.LENGTH_SHORT).show();
        }),menu.key("Details",false,this::details),menu.key("Reset",false,this::reset));
    }
    private void details(){
        menu.clear();
        var prefs=SideReminder.prefs(this);
        int checks=prefs.getInt("checks",0);
        if(checks>0)menu.card("Pose checks",prefs.getInt("hits",0)+" of "+checks+" matched since your last edit",Look.GLASS);
        menu.body("75 or higher counts as a strong match. This checks wrist angle, not the turn.");
        menu.body("Up to 4 cues · 15 min apart. Watch modes may silence cues.");
        menu.body("Arm position can mislead the watch. It can’t confirm sleep. Teach again if you change wrists or bands.");
        menu.button("Back",false,this::more);
    }
    private void reset(){
        menu.clear();menu.fixed();menu.title("Reset poses?");
        menu.body("Turns off cues and clears the saved poses and last estimate.");
        menu.pair("Keep",this::more,"Reset",()->{
            if(PulseService.active==null&&!DirectActivity.busy)SideReminder.prefs(this).edit().clear().apply();
            show(null);
        });
    }
    private void changeMode(Mode mode){
        if(PulseService.active==null&&!DirectActivity.busy)SideReminder.mode(this,mode);
        show(null);
    }
    private void report(){
        menu.clear();
        menu.title("Last recording");
        var p=SideReminder.prefs(this);
        menu.body(p.getString("summary","Previous recording"));
        menu.button("Details",false,()->{
            menu.clear();menu.title("Wrist estimates");
            menu.body(p.getString("last",""));
            menu.button("Back",false,this::report);
        });
        menu.body("Wrist estimates only. Gaps are excluded. Scores reflect similarity and stillness, not accuracy. A likely turn can still be arm movement.");
        menu.button("Done",true,()->show(null));
    }
    private void checkPose(){poses(true);}
    private void poses(boolean check){
        menu.clear();menu.fixed();
        menu.cap(check?"Check a pose":"Teach a pose",Look.INK);
        menu.body(check?"Saved poses stay intact":"Stomach optional");
        var profile=SideReminder.load(this);
        Button[] keys=new Button[4];
        for(Pose pose:Pose.values()){
            if(pose==Pose.UNKNOWN)continue;
            int n=profile.count(pose);
            var key=menu.key(pose.label.replace(" side","")+"\n"+n+"/4",false,()->{
                if(check)lesson(pose,-1);else manage(pose);
            });
            key.setContentDescription(pose.label+", "+n+" of 4 saved");
            key.setEnabled(!check||n>0);
            keys[pose.ordinal()]=key;
        }
        menu.grid(keys);
    }
    private void manage(Pose p){
        var profile=SideReminder.load(this);
        menu.clear();menu.fixed();menu.title(p.label);
        menu.body("Vary your arm position");
        Button[] keys=new Button[Profile.SLOTS];
        for(int i=0;i<keys.length;i++){
            int index=i;
            boolean empty=profile.get(p,i)==null;
            keys[i]=menu.key((i+1)+(empty?" · Add":" · Saved"),false,()->{
                if(empty){lesson(p,index);return;}
                menu.clear();menu.fixed();menu.title(p.label+" · "+(index+1));
                menu.pair("Replace",()->lesson(p,index),"Remove",()->{
                    if(PulseService.active==null&&!DirectActivity.busy)SideReminder.save(this,p,index,null);
                    show(null);
                });
                menu.single("Cancel",false,()->manage(p));
            });
        }
        menu.grid(keys);
    }
    private void lesson(Pose pose,int index){
        slot=index;
        if(PulseService.active!=null||DirectActivity.busy){show(null);return;}
        menu.clear();menu.fixed();
        menu.title(pose.label);
        menu.body("Settle · 12 s · Still · 5 s");
        menu.pair("Start",()->startSampling(pose),"Back",()->{if(index<0)checkPose();else manage(pose);});
    }
    private void startSampling(Pose pose){
        if(PulseService.active!=null||DirectActivity.busy){show(null);return;}
        teaching=pose;
        menu.clear();menu.fixed();menu.title(pose.label);
        progress=menu.line("Settle in",Look.GLASS,20);
        menu.button("Cancel",false,()->finishLesson(null));
        begin=SystemClock.elapsedRealtime()+12000;
        samples.clear();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Sensor sensor=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if(sensor==null||!manager.registerListener(this,sensor,100000,0)){
            finishLesson("Accelerometer unavailable.");return;
        }
        update.run();
    }
    private void stopSampling(){
        main.removeCallbacks(update);
        manager.unregisterListener(this);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        teaching=null;
    }
    private void finishLesson(String message){stopSampling();show(message);}
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy){}
    @Override public void onSensorChanged(SensorEvent event){
        long ms=event.timestamp/1000000;
        if(teaching==null||ms<begin)return;
        samples.add(ms,event.values[0],event.values[1],event.values[2]);
        if(!samples.ready())return;
        if(PulseService.active!=null||DirectActivity.busy){finishLesson(null);return;}
        var d=samples.direction();

        if(d==null){Look.error(menu.scroll);finishLesson("Movement detected. Rest your arm and retry.");return;}
        Profile profile=SideReminder.load(this);
        if(slot<0){
            Match result=profile.score(d,samples.scatter());
            boolean hit=result.strong()&&result.pose()==teaching;
            var prefs=SideReminder.prefs(this);
            prefs.edit().putInt("checks",prefs.getInt("checks",0)+1)
                .putInt("hits",prefs.getInt("hits",0)+(hit?1:0)).apply();
            Pose expected=teaching;
            stopSampling();
            menu.clear();menu.fixed();
            if(hit)Look.complete(menu.scroll);
            menu.title(hit?"Match":result.strong()?"Different":"Uncertain");
            menu.body("Expected · "+expected.label);
            menu.cap((result.strong()?result.pose().label:"Uncertain")+" · "+result.score()+"/100",hit?Look.GLASS:Look.WARN);
            menu.body("Wrist angle only");
            menu.pair("Again",this::checkPose,"Done",()->show(null));
            return;
        }
        Pose other=profile.conflict(teaching,slot,d);
        if(other!=null){
            Look.error(menu.scroll);
            finishLesson(other==teaching?"Already saved a similar pose. Try a different arm position.":
                "Too close to "+other.label.toLowerCase(java.util.Locale.ROOT)+". Try a different comfortable arm position.");
            return;
        }
        boolean wasReady=profile.ready();
        SideReminder.save(this,teaching,slot,d);
        profile.set(teaching,slot,d);
        Look.complete(menu.scroll);
        if(!wasReady&&profile.ready())finishLesson("Silent learning is ready. Review your next recording before enabling cues.");
        else if(!profile.ready()){
            String saved=teaching.label+" saved";
            stopSampling();
            menu.clear();menu.fixed();
            menu.title(saved);
            for(Pose p:new Pose[]{Pose.LEFT,Pose.BACK,Pose.RIGHT}){
                if(profile.count(p)!=0)continue;
                menu.button("Teach "+p.label.toLowerCase(java.util.Locale.ROOT),true,()->manage(p));
                break;
            }
            menu.button("Done",false,()->show(null));
        }else finishLesson(teaching.label+" saved.");
    }
}
