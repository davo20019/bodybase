package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.app.*;
import android.content.*;
import android.os.*;
import android.text.format.DateUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/** One reading, whether it is usual, which way they are going, and what came before it. */
public final class SugarActivity extends Activity {
    private static final int LIST=30;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private NightUi u;
    private LinearLayout body;
    private ScrollView scroll;
    private SugarHistory.All all;
    private long chosen;
    private int tries;
    private Boolean answered;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);u=new NightUi(this);chosen=b==null?0:b.getLong("chosen");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var root=u.stack(false);u.insets(root);scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        body=u.stack(false);u.pad(body,20,12);scroll.addView(body);root.addView(scroll,u.size(-1,-1));setContentView(root);
    }
    @Override public void onSaveInstanceState(Bundle out){out.putLong("chosen",chosen);super.onSaveInstanceState(out);}
    @Override public void onResume(){super.onResume();tries=0;all=SugarHistory.saved(this);draw();ask();}
    @Override public void onPause(){handler.removeCallbacksAndMessages(null);super.onPause();}

    private boolean paired(){return getSharedPreferences("mac",0).contains("token");}
    /** A reading taken on this phone that the Mac's history does not have yet. */
    private boolean waiting(){
        var latest=Latest.get(this,"glucose");var r=all.readings();
        return latest!=null&&(r.isEmpty()||latest.at()/1000>r.get(r.size()-1).at()/1000);
    }
    private void ask(){
        if(!paired())return;
        SugarHistory.refresh(this,ok->{
            if(isFinishing()||isDestroyed())return;
            answered=ok;all=SugarHistory.saved(this);draw();
            // A new reading takes a moment to reach the Mac.
            if(ok&&waiting()&&++tries<5)handler.postDelayed(this::ask,3000);
        });
    }
    private void choose(SugarHistory.Reading r,boolean top){
        chosen=r.at();draw();if(top)scroll.smoothScrollTo(0,0);
    }
    private void draw(){
        int at=scroll.getScrollY();
        body.removeAllViews();u.back(body);u.heading(body,"Blood sugar",true);
        var list=all.readings();
        if(list.isEmpty())empty();else full(list);
        scroll.post(()->scroll.scrollTo(0,at));
    }
    private void number(String value,String label,String when){
        var glass=u.glass(body,14);u.pad(glass,18,16);
        var line=u.stack(true);
        var digits=u.digits(64,SEGMENT);digits.set(value);line.addView(digits,u.size(-2,-2));
        var unit=u.text("mg/dL",BODY,GLASS_INK,true);var lp=u.size(-2,-2);lp.leftMargin=u.dp(12);lp.gravity=Gravity.BOTTOM;line.addView(unit,lp);
        glass.addView(line,u.full(0));
        if(!label.isEmpty())glass.addView(u.text(label,BODY,GLASS_INK,true),u.full(14));
        glass.addView(u.text(when,SMALL,GLASS_INK,false),u.full(label.isEmpty()?14:4));
        glass.setFocusable(true);glass.setContentDescription(value.equals("---")?when:value+" mg/dL. "+label+". "+when);
    }
    private void add(boolean primary){
        var add=u.button("Type a blood sugar",primary);add.setOnClickListener(v->startActivity(new Intent(this,GlucoseActivity.class)));
        body.addView(add,u.full(20));
    }
    private void empty(){
        var latest=Latest.get(this,"glucose");
        number(latest==null?"---":latest.value(),"",latest==null?"No reading here yet":Latest.when(this,latest.at()));
        u.note(body,!paired()?"Connect your Mac on Today to see your history.":answered==null?"Asking your Mac…":
            answered?"Your history starts with your first reading.":"Can’t reach your Mac. Your history appears when you’re on the same Wi-Fi.",14);
        add(true);
    }
    private void full(List<SugarHistory.Reading> list){
        var now=list.get(list.size()-1);
        for(var r:list)if(r.at()==chosen)now=r;
        final var r=now;
        number(Integer.toString(r.value()),SugarHistory.label(r.when()),stamp(r.at()));
        var says=u.text(r.says(),BODY,INK,true);says.setLineSpacing(0,1.3f);
        says.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(says,u.full(16));
        String trend=r.when()==null?null:all.trend().get(r.when());
        if(trend!=null)u.note(body,trend,6);
        if(waiting())u.note(body,"Your newest reading is not on your Mac yet.",8).setTextColor(WARN);
        else if(Boolean.FALSE.equals(answered))u.note(body,"Can’t reach your Mac. This is the last copy.",8);

        if(list.size()>1){
            var card=u.group(body,18);u.pad(card,12,12);
            var chart=new SugarChart(u,p->choose(p,false));card.addView(chart,u.size(-1,u.dp(230)));
            int[] usual=r.when()==null?null:all.usual().get(r.when());
            chart.show(list,r,usual);
            String kind=SugarHistory.label(r.when());
            boolean others=false;for(var x:list)others|=!Objects.equals(x.when(),r.when());
            String key=(others?"Filled dots: "+kind.toLowerCase(Locale.ROOT)+".":"")+(usual==null?"":(others?" ":"")+"Shaded: usual for you, not a medical target.");
            if(!key.isEmpty())u.note(card,key,8);
        }
        if(!r.before().isEmpty()){
            u.heading(body,"Before this reading",false);var group=u.group(body,12);
            for(var b:r.before())before(group,b,r.at());
        }
        add(false);
        u.heading(body,list.size()>LIST?"Latest "+LIST+" readings":"All readings",false);var group=u.group(body,12);
        for(int i=list.size()-1;i>=Math.max(0,list.size()-LIST);i--){
            var x=list.get(i);
            var row=u.row(group,R.drawable.ic_glucose,INK,x.value()+" mg/dL",SugarHistory.label(x.when())+", "+stamp(x.at()),v->choose(x,true));
            row.setSelected(x==r);if(x==r)row.setBackgroundColor(TINT);
        }
    }
    private void before(LinearLayout group,SugarHistory.Before b,long at){
        String ago=UsageLog.time(at-b.at())+" before";
        switch(b.what()){
            case "meal":u.row(group,R.drawable.ic_meal,INK,b.name()==null?"Meal":b.name(),"Eaten "+ago.toLowerCase(Locale.ROOT),null);break;
            case "workout":
                String name="ride".equals(b.name())?"Bike ride":"walk".equals(b.name())?"Walk":"strength".equals(b.name())?"Strength":"Workout";
                u.row(group,R.drawable.ic_health,INK,name+", "+b.minutes()+" min","Ended "+ago.toLowerCase(Locale.ROOT),null);break;
            case "sleep":u.row(group,R.drawable.ic_moon,INK,"Slept "+clock(b.from())+" to "+clock(b.at()),"Woke "+ago.toLowerCase(Locale.ROOT),null);break;
            default:
        }
    }
    private String clock(long at){return android.text.format.DateFormat.getTimeFormat(this).format(new Date(at));}
    private String stamp(long at){
        String day=Latest.when(this,at);
        return day.contains(", ")&&(day.startsWith("Today")||day.startsWith("Yesterday"))?day:
            DateUtils.formatDateTime(this,at,DateUtils.FORMAT_SHOW_DATE|DateUtils.FORMAT_ABBREV_ALL|DateUtils.FORMAT_SHOW_WEEKDAY)+", "+clock(at);
    }
}
