package dev.loor.night;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import dev.loor.night.OxygenReader.Point;

import android.os.*;
import android.view.*;
import android.widget.*;
import static dev.loor.night.NightUi.*;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@android.annotation.TargetApi(34)
public final class OxygenActivity extends Activity {
    private static final String READ=OxygenReader.READ;
    private final ZoneId zone=ZoneId.systemDefault();
    private final DateTimeFormatter fmt=DateTimeFormatter.ofPattern("MMM d · HH:mm:ss.SSS xxx",Locale.US).withZone(zone);
    private final ArrayList<Point> rows=new ArrayList<>();
    private LocalDate wake;
    private Instant from,to;
    private TextView summary,range,outcome;
    private TextView select,preview,send;
    private NightUi u;
    private BaseAdapter adapter;
    private LinearLayout panel;
    private int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private TextView button(String title,int icon,boolean solid){
        TextView b=u.button(title,solid);
        panel.addView(b,u.full(12));return b;
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);LinearLayout root=u.stack(false);u.insets(root);
        LinearLayout title=u.stack(true);
        var back=u.image(R.drawable.ic_back,ACCENT,24);
        u.pad(back,12,12);u.ripple(back,0,22);
        back.setContentDescription("Back");back.setOnClickListener(v->finish());
        title.addView(back,u.size(dp(48),dp(48)));
        title.addView(u.text("Blood oxygen",21,INK,true));u.pad(title,6,4);
        root.addView(title,u.full(0));
        panel=u.stack(false);panel.setPadding(dp(20),0,dp(20),dp(12));
        ScrollView sc=new ScrollView(this);sc.addView(panel);
        root.addView(sc,new LinearLayout.LayoutParams(-1,0,1));
        u.heading(panel,"Health Connect",false);
        u.note(panel,"Preview Samsung Health readings before sending them to your Mac.",5);
        select=button("",R.drawable.ic_clock,false);
        range=u.note(panel,"",10);
        preview=button("Preview readings",R.drawable.ic_oxygen,true);
        summary=u.note(panel,"",16);
        summary.setTextColor(INK);
        ListView list=new ListView(this);
        list.setAdapter(adapter=new BaseAdapter(){
            public int getCount(){return rows.size();}
            public Object getItem(int i){return rows.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                TextView v=recycled==null?new TextView(OxygenActivity.this):(TextView)recycled;
                Point r=rows.get(i);v.setTextSize(NightUi.SMALL);v.setTextColor(INK);v.setTypeface(u.face(false));
                v.setPadding(0,dp(11),0,dp(11));
                v.setText(fmt.format(Instant.ofEpochMilli(r.ms))+"    "+java.math.BigDecimal.valueOf(r.pct).stripTrailingZeros().toPlainString()+"%");
                return v;
            }
        });
        list.setBackground(u.round(CARD,16));list.setClipToOutline(true);list.setNestedScrollingEnabled(true);
        list.setVisibility(View.GONE);list.setPadding(dp(14),0,dp(14),0);
        var lp=u.size(-1,dp(240));lp.topMargin=dp(14);panel.addView(list,lp);
        adapter.registerDataSetObserver(new android.database.DataSetObserver(){
            @Override public void onChanged(){
                list.setVisibility(rows.isEmpty()?View.GONE:View.VISIBLE);
                lp.height=dp(Math.min(6,rows.size())*52);list.requestLayout();
            }
        });
        outcome=u.note(panel,"",10);
        send=button("Send readings to Mac",R.drawable.ic_laptop,true);
        setContentView(root);
        LocalDate now=LocalDate.now(zone);
        choose(now);
        select.setOnClickListener(v->new DatePickerDialog(this,(d,y,m,day)->choose(LocalDate.of(y,m+1,day)),wake.getYear(),wake.getMonthValue()-1,wake.getDayOfMonth()).show());
        preview.setOnClickListener(v->{
            reset();
            if(allowed())read();else requestPermissions(new String[]{READ},11);
        });
        send.setOnClickListener(v->upload());
    }
    private void choose(LocalDate day){
        wake=day;reset();
        select.setText("Wake date   ·   "+day.format(DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.US)));
        from=day.minusDays(1).atTime(18,0).atZone(zone).toInstant();
        to=day.atTime(12,0).atZone(zone).toInstant();
        if(to.isAfter(Instant.now()))to=Instant.now();
        range.setText(DateTimeFormatter.ofPattern("MMM d HH:mm").withZone(zone).format(from)+" – "+
            DateTimeFormatter.ofPattern("MMM d HH:mm").withZone(zone).format(to)+"  ·  "+zone);
        preview.setEnabled(from.isBefore(to));
        summary.setText(from.isBefore(to)?(OxygenJob.enabled(this)?"Automatic sync is enabled. Preview any night below.":"Check the time and percentage of every shared reading. Nothing is sent during preview."):"Choose a night that has already started.");
    }
    private void reset(){
        rows.clear();adapter.notifyDataSetChanged();
        outcome.setText("");send.setVisibility(View.GONE);
    }
    boolean allowed(){return checkSelfPermission(READ)==PackageManager.PERMISSION_GRANTED;}
    @Override public void onRequestPermissionsResult(int request,String[] p,int[] g){
        super.onRequestPermissionsResult(request,p,g);
        if(request!=11)return;
        if(allowed())read();
        else summary.setText("Oxygen access is off. In Health Connect → App permissions, allow BodyReadout to read oxygen saturation.");
    }
    private void busy(boolean value){
        preview.setEnabled(!value);select.setEnabled(!value);send.setEnabled(!value);
    }
    private void read(){
        choose(wake);
        if(!from.isBefore(to))return;
        busy(true);summary.setText("Checking Health Connect…");
        new OxygenReader(this,from,to,points->{
            if(isFinishing()||isDestroyed())return;
            if(!allowed()||points==null){failed();return;}
            rows.addAll(points);showReadings();
        }).read();
    }
    private void failed(){
        reset();busy(false);summary.setText("Could not read Health Connect. Check access to oxygen saturation and try again. No readings sent.");
    }
    private void showReadings(){
        busy(false);
        rows.sort(Comparator.comparingLong(p->p.ms));
        adapter.notifyDataSetChanged();
        if(rows.isEmpty()){
            summary.setText("No Samsung readings for this night. Check the date in Samsung Health and open Settings → Samsung sharing. A graph may stay in Samsung Health.");
            return;
        }
        long distinct=rows.stream().mapToLong(p->p.ms).distinct().count();
        summary.setText(rows.size()+" readings · "+distinct+" distinct times"+(distinct==1?
            "\nOne time point cannot establish an overnight trend or a nightly average.":"\nShared points only. Gaps are left blank."));
        boolean paired=getSharedPreferences("mac",0).contains("token");
        outcome.setText(paired?(OxygenJob.enabled(this)?"Recent nights sync automatically. You can also send this selection now.":"Preview only. Send these times and percentages to your paired Mac when ready."):"Pair with your Mac on the main screen, then reopen the preview to send.");
        if(paired){send.setVisibility(View.VISIBLE);send.setText("Send "+rows.size()+" readings to Mac");}
    }
    private void upload(){
        if(rows.isEmpty()||!allowed()){failed();return;}
        busy(true);
        ArrayList<Point> snapshot=new ArrayList<>(rows);
        outcome.setText("Sending over Wi-Fi…");
        new Thread(()->{
            try{
                byte[] doc=OxygenReader.encode(from.toEpochMilli(),to.toEpochMilli(),snapshot);
                if(!allowed())throw new SecurityException();
                Push.sendPreview(this,doc);
                runOnUiThread(()->{busy(false);send.setVisibility(View.GONE);outcome.setText("Mac saved "+snapshot.size()+" readings. Refresh Night Review.");});
            }catch(Exception e){runOnUiThread(()->{busy(false);outcome.setText("No confirmation. Check home Wi-Fi and the Mac receiver, then retry.");});}
        }).start();
    }
}
