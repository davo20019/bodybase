package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.os.*;
import android.text.format.DateUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/** One reading, whether it is usual, which way they are going, and what came before it. */
public final class SugarActivity extends Activity {
    private static final int LIST=30;
    private static final int[] DAYS={7,30,90};
    private static final int CHART=0,BEFORE=1,READINGS=2;
    private int range=1,tab;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private NightUi u;
    private LinearLayout body;
    private ScrollView scroll;
    private SugarHistory.All all;
    private long chosen;
    private String chosenId;
    private int tries;
    private Boolean answered;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);u=new NightUi(this);chosen=b==null?0:b.getLong("chosen");chosenId=b==null?null:b.getString("chosenId");range=b==null?1:b.getInt("range",1);tab=b==null?CHART:b.getInt("tab");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var root=u.stack(false);u.insets(root);
        u.topBar(root,"Blood sugar",u.info("this chart","Filled dots were taken at the same time of day as the selected reading. The shaded area is what is usual for you. It is not a medical target."),null);
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        body=u.stack(false);u.pad(body,20,10);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        var log=u.button("Log glucose",R.drawable.ic_glucose,true);
        log.setOnClickListener(v->startActivity(new Intent(this,GlucoseActivity.class)));
        u.footerDock(root).addView(log,u.full(0));
        setContentView(root);
    }
    // Coming back from a new entry shows that entry, not the one tapped earlier.
    @Override protected void onNewIntent(Intent next){super.onNewIntent(next);chosen=0;chosenId=null;tab=CHART;scroll.scrollTo(0,0);}
    @Override public void onSaveInstanceState(Bundle out){out.putInt("range",range);out.putInt("tab",tab);out.putLong("chosen",chosen);out.putString("chosenId",chosenId);super.onSaveInstanceState(out);}
    @Override public void onResume(){super.onResume();tries=0;all=SugarHistory.saved(this);draw();ask();}
    @Override public void onPause(){handler.removeCallbacksAndMessages(null);super.onPause();}

    private boolean paired(){return PhoneHost.LOCAL||getSharedPreferences("mac",0).contains("token");}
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
        chosen=r.at();chosenId=r.id();if(top)tab=CHART;
        draw();if(top)scroll.smoothScrollTo(0,0);
    }
    private void draw(){
        int at=scroll.getScrollY();
        body.removeAllViews();
        var list=all.readings();
        if(list.isEmpty())empty();else full(list);
        scroll.post(()->scroll.scrollTo(0,at));
    }
    private void number(String value,String label,String when){
        var glass=u.readout(body,4,value,"mg/dL",label,when);
        glass.setContentDescription(value.equals("---")?when:value+" mg/dL. "+label+". "+when);
    }
    private void banner(String badgeLabel,String message){
        var card=u.stack(false);
        card.setBackground(u.round(CARD,14,WARN,Math.max(1,u.dp(1))));
        u.pad(card,14,12);
        var pill=u.badge(badgeLabel,WARN);
        card.addView(pill,u.size(-2,-2));
        var text=u.text(message,SMALL+1,INK,false);text.setLineSpacing(0,1.3f);
        card.addView(text,u.full(8));
        body.addView(card,u.full(12));
    }
    private void empty(){
        var latest=Latest.get(this,"glucose");
        number(latest==null?"---":latest.value(),"",latest==null?"No reading yet":Latest.when(this,latest.at()));
        u.note(body,PhoneHost.LOCAL?(answered==null?"Loading history…":answered?"Your history starts with your first reading.":"Could not load local history.") :!paired()?"Connect your Mac on Today to see your history.":answered==null?"Asking your Mac…":
            answered?"Your history starts with your first reading.":"Can’t reach your Mac. Your history appears when you’re on the same Wi-Fi.",14);
    }
    private void full(List<SugarHistory.Reading> history){
        long since=System.currentTimeMillis()-DAYS[range]*DateUtils.DAY_IN_MILLIS;
        var list=history.stream().filter(x->x.at()>=since).toList();
        var now=history.get(history.size()-1);
        for(var r:list)if(r.at()==chosen&&Objects.equals(r.id(),chosenId))now=r;
        final var r=now;
        number(Integer.toString(r.value()),SugarHistory.label(r.when()),stamp(r.at()));

        if(waiting())banner("Waiting",PhoneHost.LOCAL?"Your newest reading is still being added.":"Your newest reading is not on your Mac yet.");
        else if(Boolean.FALSE.equals(answered))banner("Offline",PhoneHost.LOCAL?"Could not refresh local history.":"Can’t reach your Mac. This is the last copy.");
        u.tabs(body,10,new String[]{"Chart","Before","Readings"},tab,k->{tab=k;draw();});
        if(tab==CHART)chart(list,r);
        else if(tab==BEFORE){
            if(r.before().isEmpty()){u.note(body,"No meal, workout or sleep recorded before this reading.",14);return;}
            var group=u.group(body,10);
            for(var b:r.before())before(group,b,r.at());
        }else readings(list,r);
    }
    private void ranges(){
        u.tabs(body,10,new String[]{"7d","30d","90d"},range,k->{range=k;chosen=0;chosenId=null;draw();});
    }
    private void chart(List<SugarHistory.Reading> list,SugarHistory.Reading r){
        var insight=u.group(body,10);u.pad(insight,14,12);
        var says=u.text(r.says(),BODY,INK,true);says.setLineSpacing(0,1.3f);
        says.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);insight.addView(says,u.full(0));
        String trend=r.when()==null?null:all.trend().get(r.when());
        if(trend!=null)u.note(insight,trend,6);
        if(PhoneHost.LOCAL&&r.id()!=null){
            var pill=u.text(SugarHistory.label(r.when())+"  ▾",SMALL+1,ACCENT,true);
            pill.setContentDescription("Timing. "+SugarHistory.label(r.when())+". Change");
            pill.setGravity(Gravity.CENTER_VERTICAL);pill.setMinHeight(u.dp(48));
            u.pad(pill,16,8);u.rippleCard(pill,TINT,14,ACCENT,Math.max(1,u.dp(1)),ACCENT);u.asButton(pill);
            var plp=u.size(-2,-2);plp.topMargin=u.dp(8);insight.addView(pill,plp);
            pill.setOnClickListener(v->{
                var choices=Glucose.Timing.values();
                int selected=0;
                String[] labels=new String[choices.length];
                for(int i=0;i<choices.length;i++){
                    labels[i]=choices[i].label;
                    if(Objects.equals(choices[i].wire,r.when()))selected=i;
                }
                u.choose("When was it taken?",labels,null,selected,index->{
                    var reading=new Glucose(r.at(),Integer.toString(r.value()),choices[index]);
                    GlucoseSync.enqueue(this,reading,r.id(),r.revision()+1,id->{
                        if(id==null)Toast.makeText(this,"Could not save timing.",Toast.LENGTH_LONG).show();
                        else handler.postDelayed(this::ask,500);
                    });
                });
            });
        }

        ranges();
        if(list.isEmpty())u.note(body,"No readings in the last "+DAYS[range]+" days.",12);
        if(list.size()>1&&list.contains(r)){
            var card=u.group(body,10);u.pad(card,12,10);
            var chart=new SugarChart(u,p->choose(p,false));card.addView(chart,u.size(-1,u.dp(180)));
            int[] usual=r.when()==null?null:all.usual().get(r.when());
            chart.show(list,r,usual,DAYS[range]);
        }
    }
    private void readings(List<SugarHistory.Reading> list,SugarHistory.Reading r){
        ranges();
        if(list.isEmpty()){u.note(body,"No readings in the last "+DAYS[range]+" days.",12);return;}
        var group=u.group(body,10);
        for(int i=list.size()-1;i>=Math.max(0,list.size()-LIST);i--){
            var x=list.get(i);
            var row=u.row(group,R.drawable.ic_glucose,INK,x.value()+" mg/dL",SugarHistory.label(x.when())+", "+stamp(x.at()),v->choose(x,true));
            row.setSelected(x==r);if(x==r)u.ripple(row,TINT,0);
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
