package dev.loor.pulse;

import android.content.*;
import android.os.*;
import android.view.Display;
import java.time.*;
import java.time.format.DateTimeFormatter;
import static dev.loor.pulse.SleepPosition.*;

/** Local only. Reuses the normal Night sensor callbacks with no additional overnight wakeups. */
final class SideReminder {
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("sleep_position",0);}
    static Mode mode(Context c){
        var p=prefs(c);
        // Preserve the previous release's explicit on/off choice. New setups start silently.
        if(!p.contains("mode"))return p.getBoolean("enabled",false)?Mode.CUES:Mode.OFF;
        try{return Mode.valueOf(p.getString("mode","OFF"));}
        catch(IllegalArgumentException invalid){return Mode.OFF;}
    }
    static void mode(Context c,Mode mode){
        prefs(c).edit().putString("mode",mode.name()).remove("enabled").apply();
    }
    private static String key(Pose p,int index){
        // Slot zero retains 2.8.20's keys.
        return index==0?p.name():p.name()+"_"+index;
    }
    static Profile load(Context c){
        Profile profile=new Profile();
        var prefs=prefs(c);
        for(Pose p:Pose.values()){
            if(p==Pose.UNKNOWN)continue;
            for(int i=0;i<Profile.SLOTS;i++){
                String k=key(p,i);
                if(!prefs.contains(k+"x"))continue;
                Direction d=Direction.of(prefs.getFloat(k+"x",0),prefs.getFloat(k+"y",0),
                                         prefs.getFloat(k+"z",0));
                if(d!=null)profile.set(p,i,d);
            }
        }
        return profile;
    }
    static void save(Context c,Pose p,int index,Direction d){
        Profile profile=load(c);
        boolean ready=profile.ready();
        profile.set(p,index,d);
        var edit=prefs(c).edit().remove("checks").remove("hits");
        String k=key(p,index);
        if(d==null)edit.remove(k+"x").remove(k+"y").remove(k+"z");
        else edit.putFloat(k+"x",(float)d.x()).putFloat(k+"y",(float)d.y()).putFloat(k+"z",(float)d.z());
        if(ready!=profile.ready())edit.putString("mode",profile.ready()?"LEARN":"OFF").remove("enabled");
        edit.apply();
    }
    static boolean tick(Context c){
        try{
            var v=c.getSystemService(VibratorManager.class).getDefaultVibrator();
            if(!v.hasVibrator())return false;
            var effect=v.hasAmplitudeControl()?VibrationEffect.createOneShot(90,55):
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK);
            v.vibrate(effect,VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION));
            return true;
        }catch(RuntimeException unavailable){return false;}
    }
    static SideReminder start(PulseService owner,long start){
        Mode mode=mode(owner);
        if(mode==Mode.OFF)return null;
        Profile profile=load(owner);
        return profile.ready()?new SideReminder(owner,start,profile,mode):null;
    }

    private final PulseService owner;
    private final Profile profile;
    private final Window window=new Window();
    private final SleepPosition tracker;
    private final BatteryManager battery;
    private final Mode mode;
    private final StringBuilder history=new StringBuilder();
    private final long started=System.currentTimeMillis();
    private long savedAt;
    private boolean failed;
    private SideReminder(PulseService owner,long start,Profile profile,Mode mode){
        this.owner=owner;this.profile=profile;this.mode=mode;
        battery=owner.getSystemService(BatteryManager.class);
        tracker=new SleepPosition(start);
        savedAt=start;
    }
    void reset(){
        window.clear();
        tracker.reset(SystemClock.elapsedRealtime());
    }
    void togglePause(){tracker.paused=!tracker.paused;reset();}
    String status(){
        return tracker.paused?"Paused":mode==Mode.LEARN?"Learning":"Cues on";
    }
    String description(){
        String feature=mode==Mode.LEARN?"silent learning":"sleep cues";
        return tracker.paused?"Resume "+feature:"Pause "+feature;
    }
    void add(long ms,float[] values,NightMotion motion,Display display){
        window.add(ms,values[0],values[1],values[2]);
        if(!window.ready())return;
        long now=SystemClock.elapsedRealtime();
        boolean eligible=now>=ms && now-ms<=6500 && motion.worn==1 &&
            display.getState()!=Display.STATE_ON && !motion.awake(now) && !owner.closing;
        boolean due=tracker.observe(profile,window,eligible);
        window.clear();
        Action action=due?tracker.action(true,mode,owner.signal.current(now)>0,battery.isCharging(),now):Action.NONE;
        if(action!=Action.NONE){
            if(action==Action.VIBRATE)failed|=!tick(owner);
            history.append("\n").append(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")))
                .append(" · ").append(tracker.pose.label).append(" · ").append(tracker.score).append("/100");
            saveReport();
        }else if(now-savedAt>=15*MINUTE)saveReport();
    }
    private static String minutes(long duration){
        return (duration>0&&duration<MINUTE?"<1":Long.toString(duration/MINUTE))+" min";
    }
    void saveReport(){
        savedAt=SystemClock.elapsedRealtime();
        StringBuilder text=new StringBuilder(Instant.ofEpochMilli(started).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MMM d · h:mm a")));
        text.append(mode==Mode.LEARN?"\nSilent learning":"\nCues on");
        for(Pose p:Pose.values()){
            if(p==Pose.FRONT&&profile.count(p)==0)continue;
            text.append("\n").append(p.label).append(" · ").append(minutes(tracker.time[p.ordinal()]));
        }
        text.append("\nWeak matches within uncertain time · ").append(minutes(tracker.weakMs))
            .append("\nLikely turns · ").append(tracker.turns)
            .append("\nUnconfirmed changes · ").append(tracker.rejected)
            .append(mode==Mode.LEARN?"\nWould buzz · ":"\nCue requests · ").append(tracker.attempts)
            .append(history);
        if(failed)text.append("\nVibration unavailable");
        long total=0;
        for(long duration:tracker.time)total+=duration;
        String summary=total==0?"No estimate":"Left "+Math.round(100.0*tracker.time[Pose.LEFT.ordinal()]/total)
            +"% · Uncertain "+Math.round(100.0*tracker.time[Pose.UNKNOWN.ordinal()]/total)+"%";
        summary+=(mode==Mode.LEARN?"\nWould cue · ":"\nCue requests · ")+tracker.attempts;
        prefs(owner).edit().putString("last",text.toString()).putString("summary",summary).apply();
    }
}
