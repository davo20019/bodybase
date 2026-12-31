package dev.loor.night;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.text.SpannableString;
import android.text.style.ImageSpan;
import android.view.*;
import android.widget.*;
import dev.loor.night.OxygenReader.Point;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static dev.loor.night.NightUi.*;

@android.annotation.TargetApi(34)
public final class OxygenActivity extends Activity {
    private static final String READ=OxygenReader.READ;
    private final ZoneId zone=ZoneId.systemDefault();
    private final DateTimeFormatter fmt=DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(),"MMMd jmm"),Locale.getDefault()).withZone(zone);
    private final ArrayList<Point> rows=new ArrayList<>();
    private LocalDate wake;
    private Instant from,to;
    private TextView summary,range,outcome,statsTitle,statsBadge,statsDetail;
    private TextView select,preview,send;
    private NightUi u;
    private LinearLayout panel,statsCard,listGroup;
    private TextView button(String title,int iconRes,boolean primary){
        TextView b=u.button(title,iconRes,primary);
        panel.addView(b,u.full(12));return b;
    }
    private void styleIconButton(TextView b,String title,int iconRes,boolean primary){
        int color=primary?ON_ACCENT:ACCENT;
        b.setTextColor(color);b.setTextSize(primary?18:BODY);b.setMinHeight(u.dp(primary?54:50));
        if(primary)u.ripple(b,ACCENT,16,ON_ACCENT);
        else u.rippleCard(b,CARD,16,EDGE,Math.max(1,u.dp(3)/2),ACCENT);
        SpannableString label=new SpannableString("   "+title);
        label.setSpan(new ImageSpan(u.icon(iconRes,color,20),ImageSpan.ALIGN_CENTER),0,1,0);
        b.setText(label);b.setContentDescription(title);
    }
    private static String pct(double v){return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);LinearLayout root=u.stack(false);u.insets(root);
        u.topBar(root,"Blood oxygen",null,null);
        panel=u.stack(false);panel.setPadding(u.dp(20),u.dp(12),u.dp(20),u.dp(16));
        ScrollView sc=new ScrollView(this);sc.setVerticalScrollBarEnabled(false);sc.addView(panel);
        root.addView(sc,new LinearLayout.LayoutParams(-1,0,1));
        select=button("",R.drawable.ic_clock,false);
        range=u.note(panel,"",10);
        preview=button("Preview readings",R.drawable.ic_oxygen,true);
        summary=u.note(panel,"",16);
        summary.setTextColor(INK);

        statsCard=u.group(panel,14);u.pad(statsCard,16,14);statsCard.setVisibility(View.GONE);
        var head=u.stack(true);
        statsTitle=u.text("",BODY,INK,true);
        head.addView(statsTitle,new LinearLayout.LayoutParams(0,-2,1));
        statsBadge=u.badge("",ACCENT);
        var blp=u.size(-2,-2);blp.leftMargin=u.dp(8);
        head.addView(statsBadge,blp);
        statsCard.addView(head,u.full(0));
        statsDetail=u.note(statsCard,"",6);

        listGroup=u.group(panel,12);listGroup.setVisibility(View.GONE);

        outcome=u.note(panel,"",12);
        send=button((PhoneHost.LOCAL?"Import readings":"Send readings to Mac"),PhoneHost.LOCAL?R.drawable.ic_phone:R.drawable.ic_laptop,true);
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
        styleIconButton(select,"Wake date · "+day.format(DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.US)),R.drawable.ic_clock,false);
        from=day.minusDays(1).atTime(18,0).atZone(zone).toInstant();
        to=day.atTime(12,0).atZone(zone).toInstant();
        if(to.isAfter(Instant.now()))to=Instant.now();
        range.setText(fmt.format(from)+" – "+
            fmt.format(to));
        preview.setEnabled(from.isBefore(to));
        summary.setVisibility(View.VISIBLE);
        summary.setText(from.isBefore(to)?(PhoneHost.LOCAL?"":"Nothing is sent until you tap Send."):"Choose a night that has already started.");
    }
    private void reset(){
        rows.clear();
        statsCard.setVisibility(View.GONE);
        listGroup.removeAllViews();listGroup.setVisibility(View.GONE);
        summary.setVisibility(View.VISIBLE);
        outcome.setText("");send.setVisibility(View.GONE);
        styleIconButton(preview,"Preview readings",R.drawable.ic_oxygen,true);
    }
    boolean allowed(){return checkSelfPermission(READ)==PackageManager.PERMISSION_GRANTED;}
    @Override public void onRequestPermissionsResult(int request,String[] p,int[] g){
        super.onRequestPermissionsResult(request,p,g);
        if(request!=11)return;
        if(allowed())read();
        else summary.setText("Allow BodyReadout to read oxygen saturation in Health Connect.");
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
        reset();busy(false);summary.setText("Couldn’t read Health Connect. Check its oxygen permission and try again.");
    }
    private void showReadings(){
        busy(false);
        rows.sort(Comparator.comparingLong(p->p.ms));
        listGroup.removeAllViews();
        if(rows.isEmpty()){
            statsCard.setVisibility(View.GONE);
            listGroup.setVisibility(View.GONE);
            summary.setVisibility(View.VISIBLE);
            summary.setText("No readings for this night");
            return;
        }
        double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;
        for(Point r:rows){min=Math.min(min,r.pct);max=Math.max(max,r.pct);}
        long distinct=rows.stream().mapToLong(p->p.ms).distinct().count();
        summary.setVisibility(View.GONE);
        statsCard.setVisibility(View.VISIBLE);
        u.set(statsTitle,rows.size()+(rows.size()==1?" reading":" readings"));
        String span=min==max?pct(min)+"%":pct(min)+"–"+pct(max)+"%";
        u.styleBadge(statsBadge,span,ACCENT);
        u.set(statsDetail,distinct==1?"All at one time":"");statsDetail.setVisibility(statsDetail.length()==0?View.GONE:View.VISIBLE);

        listGroup.setVisibility(View.VISIBLE);
        for(int i=0;i<rows.size();i++){
            if(i>0)u.divider(listGroup,16);
            Point r=rows.get(i);
            var row=u.stack(true);u.pad(row,16,12);
            var ts=u.text(fmt.format(Instant.ofEpochMilli(r.ms)),SMALL,SOFT,false);
            row.addView(ts,new LinearLayout.LayoutParams(0,-2,1));
            var val=u.text(pct(r.pct)+"%",BODY,INK,true);
            var vlp=u.size(-2,-2);vlp.leftMargin=u.dp(12);
            row.addView(val,vlp);
            listGroup.addView(row,u.full(0));
        }

        styleIconButton(preview,"Preview readings",R.drawable.ic_oxygen,false);
        boolean paired=getSharedPreferences("mac",0).contains("token");
        int sendIcon=PhoneHost.LOCAL?R.drawable.ic_phone:R.drawable.ic_laptop;
        if(PhoneHost.LOCAL){
            outcome.setText("");
            send.setVisibility(View.VISIBLE);
            styleIconButton(send,"Import "+rows.size()+" readings",sendIcon,true);
            return;
        }
        outcome.setText(paired?"":"Connect your Mac on Today to send.");
        if(paired){
            send.setVisibility(View.VISIBLE);
            styleIconButton(send,"Send "+rows.size()+" readings to Mac",sendIcon,true);
        }
    }
    private void upload(){
        if(rows.isEmpty()||!allowed()){failed();return;}
        busy(true);
        ArrayList<Point> snapshot=new ArrayList<>(rows);
        outcome.setText((PhoneHost.LOCAL?"Importing…":"Sending over Wi-Fi…"));
        new Thread(()->{
            try{
                byte[] doc=OxygenReader.encode(from.toEpochMilli(),to.toEpochMilli(),snapshot);
                if(!allowed())throw new SecurityException();
                Push.sendPreview(this,doc);
                runOnUiThread(()->{busy(false);send.setVisibility(View.GONE);outcome.setText((PhoneHost.LOCAL?"Saved ":"Mac saved ")+snapshot.size()+" readings");});
            }catch(Exception e){runOnUiThread(()->{busy(false);outcome.setText((PhoneHost.LOCAL?"Couldn’t save. Check free space and try again.":"Your Mac didn’t confirm. Check Wi-Fi and try again."));});}
        }).start();
    }
}
