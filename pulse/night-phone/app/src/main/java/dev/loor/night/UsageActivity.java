package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.app.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/** Today's phone time, and the switch that shares it with the paired Mac. */
public final class UsageActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private NightUi u;
    private LinearLayout body;
    private boolean asked;
    private TextView sent;
    private final SharedPreferences.OnSharedPreferenceChangeListener watch=(p,key)->{if("saved".equals(key))runOnUiThread(this::sent);};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);u=new NightUi(this);asked=b!=null&&b.getBoolean("asked");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var root=u.stack(false);u.insets(root);var scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        body=u.stack(false);u.pad(body,20,12);scroll.addView(body);root.addView(scroll,u.size(-1,-1));setContentView(root);
    }
    @Override public void onSaveInstanceState(Bundle out){out.putBoolean("asked",asked);super.onSaveInstanceState(out);}
    @Override public void onPause(){UsageLog.prefs(this).unregisterOnSharedPreferenceChangeListener(watch);super.onPause();}
    @Override public void onDestroy(){worker.shutdown();super.onDestroy();}
    @Override public void onResume(){
        super.onResume();UsageLog.prefs(this).registerOnSharedPreferenceChangeListener(watch);
        if(asked&&UsageLog.allowed(this)){asked=false;UsageLog.enable(this);}
        draw();
    }
    private void draw(){
        body.removeAllViews();u.back(body);u.heading(body,"Phone use",true);
        if(!UsageLog.enabled(this)||!UsageLog.allowed(this)){off();return;}
        UsageJob.now(this);
        worker.execute(()->{
            List<UsageLog.Day> days;
            try{days=UsageLog.days(this,0);}catch(RuntimeException e){days=List.of();}
            var today=days.isEmpty()?null:days.get(days.size()-1);
            var totals=today==null?new LinkedHashMap<String,Long>():UsageMath.totals(today.uses());
            var labels=new HashMap<String,String>();for(String app:totals.keySet())labels.put(app,UsageLog.label(this,app));
            runOnUiThread(()->{if(!isDestroyed()&&body.getChildCount()==2)on(today,totals,labels);});
        });
    }
    private void off(){
        u.note(body,"See how phone time lines up with your sleep.",8);
        u.note(body,"Your Mac gets which apps you open and for how long. Never what is on the screen. An AI you connect there can read it.",10);
        var start=u.button("Turn on",true);body.addView(start,u.full(18));
        start.setOnClickListener(v->{
            if(!UsageLog.paired(this)){Toast.makeText(this,"Connect your Mac first",Toast.LENGTH_LONG).show();return;}
            if(UsageLog.allowed(this)){UsageLog.enable(this);draw();return;}
            asked=true;
            Toast.makeText(this,"Choose BodyReadout and allow it",Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        });
        if(!asked)return;
        u.note(body,"If Android says the setting is restricted, open App info, tap the three dots at the top, then Allow restricted settings.",16);
        var info=u.button("App info",false);body.addView(info,u.full(10));
        info.setOnClickListener(v->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName()))));
    }
    private void on(UsageLog.Day today,LinkedHashMap<String,Long> totals,Map<String,String> labels){
        long all=0;for(long ms:totals.values())all+=ms;
        long min=Math.round(all/60000.0);int unlocks=today==null?0:today.unlocks();
        var glass=u.glass(body,16);u.pad(glass,18,18);glass.setGravity(Gravity.CENTER_HORIZONTAL);
        var digits=u.digits(64,SEGMENT);digits.set(String.format(Locale.US,"%d:%02d",min/60,min%60));glass.addView(digits,u.size(-2,-2));
        var words=u.text("Hours on your phone today",BODY,GLASS_INK,true);words.setGravity(Gravity.CENTER);glass.addView(words,u.full(12));
        var more=u.text(unlocks==1?"1 unlock":unlocks+" unlocks",SMALL,GLASS_INK,false);more.setGravity(Gravity.CENTER);glass.addView(more,u.full(4));
        glass.setContentDescription(UsageLog.time(all)+" on your phone today. "+more.getText());

        Set<String> hidden=UsageLog.names(this,"hidden");
        if(!totals.isEmpty()){
            u.heading(body,"Apps",false);u.note(body,"Tap one to hide its name.",6);
            var list=u.group(body,12);int shown=0;long unnamed=0;
            for(var e:totals.entrySet()){
                if(hidden.contains(e.getKey())){unnamed+=e.getValue();continue;}
                if(++shown>10)continue;
                String name=labels.get(e.getKey());
                var row=u.row(list,R.drawable.ic_phone,ACCENT,name,UsageLog.time(e.getValue()),v->hide(e.getKey(),name));
                try{
                    var icon=(ImageView)row.getChildAt(0);icon.setImageDrawable(getPackageManager().getApplicationIcon(e.getKey()));icon.clearColorFilter();
                }catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
            }
            if(unnamed>0)u.row(list,R.drawable.ic_shield,ACCENT,"Hidden apps",UsageLog.time(unnamed),null);
        }
        if(!hidden.isEmpty()){
            var review=u.button("Change hidden apps",false);review.setOnClickListener(v->unhide());body.addView(review,u.full(14));
        }
        var stop=u.button("Turn off",false);stop.setOnClickListener(v->stop());body.addView(stop,u.full(12));
        sent=u.note(body,"",14);sent();
    }
    private void sent(){
        long saved=UsageLog.prefs(this).getLong("saved",0);
        if(sent!=null)sent.setText(saved==0?"Waiting for your Mac.":"Last sent to your Mac: "+Latest.when(this,saved)+".");
    }
    private void hide(String app,String name){
        new AlertDialog.Builder(this).setTitle("Hide "+name+"?")
            .setMessage("Its time still counts, but its name is removed here and on your Mac, including past days.")
            .setNegativeButton("Cancel",null).setPositiveButton("Hide",(d,v)->{UsageLog.hide(this,app);draw();}).show();
    }
    private void unhide(){
        String[] apps=UsageLog.names(this,"hidden").toArray(new String[0]),names=new String[apps.length];
        boolean[] on=new boolean[apps.length];
        for(int i=0;i<apps.length;i++){names[i]=UsageLog.label(this,apps[i]);on[i]=true;}
        new AlertDialog.Builder(this).setTitle("Hidden apps").setMultiChoiceItems(names,on,(d,i,yes)->on[i]=yes)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",(d,v)->{
                var keep=new TreeSet<String>();for(int i=0;i<apps.length;i++)if(on[i])keep.add(apps[i]);
                UsageLog.show(this,keep);draw();
            }).show();
    }
    private void stop(){
        new AlertDialog.Builder(this).setTitle("Turn off phone use?").setMessage("Keep or delete the days already on your Mac?")
            .setNeutralButton("Cancel",null).setNegativeButton("Delete them",(d,v)->{UsageLog.disable(this,true);draw();})
            .setPositiveButton("Keep them",(d,v)->{UsageLog.disable(this,false);draw();}).show();
    }
}
