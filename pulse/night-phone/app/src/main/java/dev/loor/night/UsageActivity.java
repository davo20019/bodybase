package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.provider.Settings;
import android.text.TextUtils;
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
    private int drawGen;
    private TextView sent;
    private final SharedPreferences.OnSharedPreferenceChangeListener watch=(p,key)->{if("saved".equals(key))runOnUiThread(this::sent);};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);u=new NightUi(this);asked=b!=null&&b.getBoolean("asked");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var root=u.stack(false);u.insets(root);
        u.topBar(root,"Phone use",null,null);
        var scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        body=u.stack(false);u.pad(body,20,12);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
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
        int token=++drawGen;
        body.removeAllViews();
        if(!UsageLog.enabled(this)||!UsageLog.allowed(this)){off();return;}
        var loading=u.note(body,"Loading today’s phone use…",12);
        UsageJob.now(this);
        worker.execute(()->{
            List<UsageLog.Day> days;
            try{days=UsageLog.days(this,0);}catch(RuntimeException e){days=List.of();}
            var today=days.isEmpty()?null:days.get(days.size()-1);
            var totals=today==null?new LinkedHashMap<String,Long>():UsageMath.totals(today.uses());
            var labels=new HashMap<String,String>();for(String app:totals.keySet())labels.put(app,UsageLog.label(this,app));
            runOnUiThread(()->{
                if(!isDestroyed()&&drawGen==token){
                    body.removeView(loading);
                    on(today,totals,labels);
                }
            });
        });
    }
    private void off(){
        u.note(body,(PhoneHost.LOCAL?"Compares app time with your sleep. App names and times stay on this phone, never what’s on the screen.":"Sends app names and times to your Mac, never what’s on the screen. An AI you connect there can read them."),10);
        var start=u.button(UsageLog.allowed(this)?"Turn on":"Allow usage access",true);body.addView(start,u.full(18));
        start.setOnClickListener(v->{
            if(!UsageLog.paired(this)){Toast.makeText(this,"Connect your Mac first",Toast.LENGTH_LONG).show();return;}
            if(UsageLog.allowed(this)){UsageLog.enable(this);draw();return;}
            asked=true;
            Toast.makeText(this,"Choose BodyReadout and allow it",Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        });
        if(!asked)return;
        u.note(body,"Setting restricted? Open App info, tap ⋮, then Allow restricted settings.",16);
        var info=u.button("App info",false);body.addView(info,u.full(10));
        info.setOnClickListener(v->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName()))));
    }
    private void appRow(LinearLayout list,String pkg,int fallbackIcon,String name,long ms,long maxMs,View.OnClickListener click){
        if(list.getChildCount()>0)u.divider(list,62);
        var row=u.stack(true);u.pad(row,14,12);row.setMinimumHeight(u.dp(62));
        ImageView icon=u.image(fallbackIcon,click!=null?ACCENT:SOFT,20);
        boolean loadedAppIcon=false;
        if(pkg!=null){
            try{
                icon.setImageDrawable(getPackageManager().getApplicationIcon(pkg));
                icon.clearColorFilter();
                icon.setLayoutParams(u.size(u.dp(36),u.dp(36)));
                loadedAppIcon=true;
            }catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
        }
        if(!loadedAppIcon){
            int chipBg=click!=null?Color.argb(NightUi.dark()?34:20,Color.red(ACCENT),Color.green(ACCENT),Color.blue(ACCENT)):BG;
            icon.setBackground(u.round(chipBg,11));u.pad(icon,8,8);
            icon.setLayoutParams(u.size(u.dp(36),u.dp(36)));
        }
        row.addView(icon);

        var col=u.stack(false);
        var top=u.stack(true);
        var title=u.text(name,BODY,INK,true);
        title.setMaxLines(1);title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        String durText=UsageLog.time(ms);
        var dur=u.text(durText,SMALL,SOFT,true);dur.setSingleLine(true);
        var dlp=u.size(-2,-2);dlp.leftMargin=u.dp(10);
        top.addView(dur,dlp);
        col.addView(top,u.full(0));

        float frac=Math.max(0.03f,Math.min(1f,ms/(float)Math.max(1L,maxMs)));
        var track=u.stack(true);track.setBackground(u.round(LINE,3));track.setClipToOutline(true);
        var fill=new View(this);fill.setBackground(u.round(pkg!=null?ACCENT:SOFT,3));
        track.addView(fill,new LinearLayout.LayoutParams(0,-1,frac));
        if(frac<1f)track.addView(new View(this),new LinearLayout.LayoutParams(0,-1,1f-frac));
        var tlp=u.full(8);tlp.height=u.dp(5);
        col.addView(track,tlp);

        var clp=new LinearLayout.LayoutParams(0,-2,1);clp.leftMargin=u.dp(12);
        row.addView(col,clp);
        row.setContentDescription(name+", "+durText);
        if(click!=null){u.ripple(row,Color.TRANSPARENT,8);u.asButton(row);row.setOnClickListener(click);}
        list.addView(row,u.full(0));
    }
    private void on(UsageLog.Day today,LinkedHashMap<String,Long> totals,Map<String,String> labels){
        long all=0;for(long ms:totals.values())all+=ms;
        long min=Math.round(all/60000.0);int unlocks=today==null?0:today.unlocks();
        var glass=u.glass(body,8);u.pad(glass,18,13);glass.setGravity(Gravity.CENTER_HORIZONTAL);
        var digits=u.digits(64,SEGMENT);digits.set(String.format(Locale.US,"%d:%02d",min/60,min%60));glass.addView(digits,u.size(-2,-2));
        var words=u.text("Hours on your phone today",BODY,GLASS_INK,true);words.setGravity(Gravity.CENTER);glass.addView(words,u.full(12));
        var more=u.text(unlocks==1?"1 unlock":unlocks+" unlocks",SMALL,GLASS_INK,false);more.setGravity(Gravity.CENTER);glass.addView(more,u.full(4));
        glass.setContentDescription(UsageLog.time(all)+" on your phone today. "+more.getText());

        Set<String> hidden=UsageLog.names(this,"hidden");
        if(!totals.isEmpty()){
            var visibleEntries=new ArrayList<Map.Entry<String,Long>>();
            long unnamed=0,maxMs=1;
            for(var e:totals.entrySet()){
                if(hidden.contains(e.getKey())){unnamed+=e.getValue();continue;}
                if(visibleEntries.size()<10){
                    visibleEntries.add(e);
                    if(e.getValue()>maxMs)maxMs=e.getValue();
                }
            }
            if(unnamed>maxMs)maxMs=unnamed;
            u.heading(body,"Apps · Tap to hide a name",false);
            var list=u.group(body,12);
            for(var e:visibleEntries){
                String name=labels.get(e.getKey());
                appRow(list,e.getKey(),R.drawable.ic_phone,name,e.getValue(),maxMs,v->hide(e.getKey(),name));
            }
            if(unnamed>0)appRow(list,null,R.drawable.ic_shield,"Hidden apps",unnamed,maxMs,null);
        }
        if(!hidden.isEmpty()){
            var review=u.button("Change hidden apps",false);review.setOnClickListener(v->unhide());body.addView(review,u.full(14));
        }
        var stop=u.stopButton("Turn off",false);stop.setOnClickListener(v->stop());body.addView(stop,u.full(12));
        sent=u.note(body,"",14);sent();
    }
    private void sent(){
        long saved=UsageLog.prefs(this).getLong("saved",0);
        if(sent!=null)sent.setText(saved==0?(PhoneHost.LOCAL?"Not saved yet":"Waiting for your Mac"):(PhoneHost.LOCAL?"Saved ":"Sent to your Mac ")+Latest.when(this,saved));
    }
    private void hide(String app,String name){
        var dlg=new AlertDialog.Builder(this).setTitle("Hide "+name+"?")
            .setMessage((PhoneHost.LOCAL?"Its time still counts. Remove the name from past days too.":"Its time still counts, but its name is removed here and on your Mac, including past days."))
            .setNegativeButton("Cancel",null).setPositiveButton("Hide",(d,v)->{UsageLog.hide(this,app);draw();}).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
    }
    private void unhide(){
        String[] apps=UsageLog.names(this,"hidden").toArray(new String[0]),names=new String[apps.length];
        boolean[] on=new boolean[apps.length];
        for(int i=0;i<apps.length;i++){names[i]=UsageLog.label(this,apps[i]);on[i]=true;}
        var dlg=new AlertDialog.Builder(this).setTitle("Hidden apps").setMultiChoiceItems(names,on,(d,i,yes)->on[i]=yes)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",(d,v)->{
                var keep=new TreeSet<String>();for(int i=0;i<apps.length;i++)if(on[i])keep.add(apps[i]);
                UsageLog.show(this,keep);draw();
            }).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
    }
    private void stop(){
        var dlg=new AlertDialog.Builder(this).setTitle("Turn off phone use?").setMessage((PhoneHost.LOCAL?"Keep or delete saved days on this phone?":"Keep or delete the days already on your Mac?"))
            .setNeutralButton("Cancel",null).setNegativeButton("Delete them",(d,v)->{UsageLog.disable(this,true);draw();})
            .setPositiveButton("Keep them",(d,v)->{UsageLog.disable(this,false);draw();}).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
    }
}
