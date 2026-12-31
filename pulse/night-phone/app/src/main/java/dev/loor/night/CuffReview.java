package dev.loor.night;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.json.*;
import static dev.loor.night.NightUi.*;

final class CuffReview {
    static final int PICK=482;
    private final NightUi ui;
    private final LinearLayout box,report;
    private final TextView advance,cancel,instruction,setup,upload;
    private int offset,generation;
    private long next,delivered;
    private boolean loading,detailed;
    private String previous;
    private static final String[] keys={"cuff","watch","ring"};
    private static final String[] titles={"Cuff arm","Watch wrist","Ring hand"};
    private static final String[] sides={"Unknown","Left","Right"};
    CuffReview(NightUi ui,LinearLayout parent){
        this.ui=ui;
        box=ui.stack(false);parent.addView(box,ui.full(10));
        ui.heading(box,"Cuff investigation",false);
        var controls=ui.group(box,8);ui.pad(controls,14,12);
        setup=ui.button("Sensor placement",false);
        controls.addView(setup,ui.full(0));setup.setOnClickListener(v->position(0));
        instruction=ui.live(controls,8);
        advance=ui.button("Prepare watch",true);controls.addView(advance,ui.full(10));
        advance.setOnClickListener(v->{CuffSession.advance(ui.a);refresh();});
        cancel=ui.button("Cancel session",false);controls.addView(cancel,ui.full(6));
        cancel.setOnClickListener(v->{CuffSession.cancel(ui.a);refresh();});
        report=ui.stack(false);box.addView(report,ui.full(0));
        upload=ui.button("Import continuous ECG",false);box.addView(upload,ui.full(10));
        upload.setOnClickListener(v->new AlertDialog.Builder(ui.a).setTitle("Import ECG samples")
            .setMessage("Choose an ECG export in CSV format. It stays on this phone and out of assistant reports.")
            .setNegativeButton("Cancel",null).setPositiveButton("Choose CSV",(d,w)->{
                if(visible())ui.a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),PICK);
            }).show());
    }
    private void position(int i){
        if(!visible()||i==keys.length)return;
        String value=CuffSession.position(ui.a,keys[i]);
        int selected=value.equals("left")?1:value.equals("right")?2:0;
        new AlertDialog.Builder(ui.a).setTitle(titles[i]).setSingleChoiceItems(sides,selected,(d,n)->{
            PressureSync.prefs(ui.a).edit().putString("side_"+keys[i],sides[n].toLowerCase(Locale.ROOT)).apply();
            d.dismiss();position(i+1);refresh();
        }).setNegativeButton("Close",null).show();
    }
    void load(Intent data){
        if(!visible()||data==null||data.getData()==null||!"content".equals(data.getData().getScheme()))return;
        upload.setEnabled(false);upload.setText("Importing…");
        new Thread(()->{
            String result;
            try(var file=ui.a.getContentResolver().openFileDescriptor(data.getData(),"r")){
                if(file==null)throw new java.io.IOException();
                result="Imported "+PhoneHost.call(ui.a,"cuff_import",""+file.getFd())+" ECG samples";
            }catch(Exception ex){result="Import failed. The CSV needs timestamp_ms and ecg_mv columns.";}
            String text=result;
            ui.a.runOnUiThread(()->{
                if(ui.a.isDestroyed())return;
                upload.setEnabled(true);upload.setText("Import continuous ECG");
                Toast.makeText(ui.a,text,Toast.LENGTH_LONG).show();pause();refresh();
            });
        },"cuff-import").start();
    }
    boolean visible(){
        try{return !PhoneHost.paused(ui.a)&&!GuestMode.get(ui.a).state().active();}
        catch(RuntimeException unavailable){return false;}
    }
    void pause(){generation++;loading=false;next=0;}
    void refresh(){
        if(!visible()){
            CuffSession.cancel(ui.a);box.setVisibility(View.GONE);pause();return;
        }
        box.setVisibility(View.VISIBLE);
        int phase=CuffSession.phase();
        setup.setEnabled(phase==0);
        setup.setText("Cuff "+CuffSession.position(ui.a,"cuff")+" · Watch "+CuffSession.position(ui.a,"watch")
            +" · Ring "+CuffSession.position(ui.a,"ring")+"  ›");
        String label=CuffSession.label();
        ui.set(instruction,label);
        advance.setVisibility(phase==3?View.GONE:View.VISIBLE);
        advance.setText(phase==0?"Prepare watch":phase==1?"Mark start":"Mark end");
        cancel.setVisibility(phase==0?View.GONE:View.VISIBLE);
        long last=PressureSync.prefs(ui.a).getLong("delivered",0);
        if(last!=delivered){delivered=last;offset=0;pause();}
        if(loading||SystemClock.elapsedRealtime()<next)return;
        loading=true;
        int ticket=++generation,selected=offset;
        new Thread(()->{
            String value;
            try{value=PhoneHost.call(ui.a,"cuff_review",""+selected);}
            catch(RuntimeException e){value="";}
            String response=value;
            ui.a.runOnUiThread(()->{
                if(ticket!=generation||ui.a.isDestroyed()||ui.a.isFinishing())return;
                loading=false;next=SystemClock.elapsedRealtime()+10000;
                if(!visible()||response.equals(previous))return;
                report.removeAllViews();
                try{render(new JSONObject(response));previous=response;}
                catch(JSONException|RuntimeException e){
                    previous=null;ui.note(report,"Report unavailable. Retrying…",8);
                }
            });
        },"cuff-review").start();
    }
    private void select(int i){offset=i;pause();refresh();}
    private void render(JSONObject data)throws JSONException{
        if(data.isNull("reading")){ui.note(report,"No readings yet",8);return;}
        JSONObject r=data.getJSONObject("reading"),q=data.getJSONObject("quality"),w=data.getJSONObject("watch");
        int total=data.getInt("total");
        var card=ui.group(report,10);ui.pad(card,16,14);var more=ui.stack(false);
        String when=DateTimeFormatter.ofPattern("MMM d · h:mm:ss a").withZone(ZoneId.systemDefault()).format(Instant.parse(r.getString("at")));
        ui.note(card,when+" · "+(offset+1)+" of "+total,0);
        String flag=r.isNull("irregular")?"Flag unknown":r.getBoolean("irregular")?"Pulse flagged":"No pulse flag";
        card.addView(ui.text(r.getInt("systolic")+"/"+r.getInt("diastolic")+"  ·  "+flag,SECTION,INK,true),ui.full(6));
        ui.note(card,"Cuff movement · "+q.getString("movement")+"\nCuff fit · "+q.getString("fit"),6);
        var p=q.getJSONObject("placement");
        ui.note(more,"Cuff "+p.getString("cuff")+" · Watch "+p.getString("watch")+" · Ring "+p.getString("ring"),6);
        if(!p.getString("cuff").equals("unknown")&&p.getString("watch").equals(p.getString("cuff")))
            ui.note(card,"Same arm. Inflation can suppress the watch pulse.",6);
        if(!p.getString("cuff").equals("unknown")&&p.getString("ring").equals(p.getString("cuff")))
            ui.note(card,"The ring may also be affected by cuff pressure.",6);
        ui.note(more,"Timing · "+data.getString("timing")+"\nWatch · "+w.getString("state"),8);
        if(w.has("intervals")){
            ui.note(more,"Assessed reports "+w.getJSONObject("intervals").getInt("assessed")
                +" · Large interval changes "+w.getInt("large_changes")
                +"\nMotion samples "+w.getInt("motion_samples")+" · Optical samples "+w.getInt("optical_samples")
                +"\nClock uncertainty ±"+w.getLong("uncertainty_ms")+" ms",6);
        }
        var all=w.optJSONObject("entire_capture");
        if(all!=null)ui.note(more,"Whole watch session · "+all.optInt("motion_samples")+" motion and "
            +all.optInt("optical_samples")+" optical samples. Timing uncertain.",6);
        if(w.has("optical_observed_ms"))ui.note(more,"Optical coverage · "+w.optLong("optical_observed_ms")/1000.0
            +" s of "+w.optLong("window_ms")/1000.0+" s · "+w.optInt("optical_gaps")+" gaps",6);
        var ring=data.optJSONObject("ring");
        if(ring!=null&&ring.has("pulse")){
            var pulse=ring.getJSONObject("pulse");
            ui.note(more,"Ring pulse · "+(pulse.isNull("average")?"No samples":pulse.getDouble("average")+" bpm over "+pulse.getInt("seconds")+" observed seconds"),7);
        }
        var ecg=data.getJSONObject("ecg");
        var exact=ecg.optJSONObject("linked");
        if(exact!=null){
            ui.note(card,"Linked ECG · "+String.format(Locale.US,"%+.1f s",exact.getLong("delay_from_cuff_ms")/1000.0)
                +" from cuff time · "+exact.getInt("sequence_breaks")+" packet gaps",9);
            String recorded=exact.getString("recording_id");
            var view=ui.button("View linked ECG",false);card.addView(view,ui.full(6));
            view.setOnClickListener(v->PhoneHost.openEcg(ui.a,recorded));
        }else ui.note(card,ecg.optBoolean("requested")?"ECG requested · recording unavailable or pending":"No linked ECG",7);
        int nearby=ecg.getJSONArray("nearby_only").length();
        if(nearby>0)ui.note(more,nearby+" other nearby ECG(s) · unlinked",6);
        var imported=data.getJSONArray("continuous_ecg");
        for(int i=0;i<imported.length();i++){
            var file=imported.getJSONObject(i);
            if(file.optBoolean("unreadable")){ui.note(card,"Unreadable ECG file",6);continue;}
            ui.note(card,"Imported ECG · "+file.getLong("observed_ms")/1000.0+" s observed · "+file.getInt("gaps")+" gaps",8);
            JSONArray samples=file.getJSONArray("envelope");
            var preview=new View(ui.a){
                final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
                protected void onDraw(Canvas c){
                    pen.setColor(ACCENT);pen.setStrokeWidth(Math.max(1f,getWidth()/280f));
                    double low=Double.MAX_VALUE,high=-Double.MAX_VALUE;
                    for(int j=0;j<samples.length();j++){
                        var s=samples.optJSONArray(j);low=Math.min(low,s.optDouble(1));high=Math.max(high,s.optDouble(2));
                    }
                    double scale=(getHeight()-6)/Math.max(0.001,high-low);
                    for(int j=0;j<samples.length();j++){
                        var s=samples.optJSONArray(j);float x=(s.optInt(0)+0.5f)*getWidth()/240f;
                        c.drawLine(x,3+(float)((high-s.optDouble(2))*scale),x,4+(float)((high-s.optDouble(1))*scale),pen);
                    }
                }
            };
            preview.setContentDescription("Imported ECG amplitude range over the review window");
            card.addView(preview,ui.size(-1,ui.dp(72)));
            ui.note(card,"Amplitude overview · file clock, unverified",0);
        }
        var comparison=data.getJSONObject("comparison");
        ui.note(more,"This and earlier readings · "+comparison.getJSONObject("flagged").optInt("readings")+" flagged · "
            +comparison.getJSONObject("unflagged").optInt("readings")+" unflagged · "
            +comparison.getJSONObject("unreported").optInt("readings")+" unknown",10);
        for(String group:new String[]{"flagged","unflagged"}){
            var counts=comparison.getJSONObject(group);
            if(counts.optInt("readings")==0)continue;
            int varied=counts.optInt("watch interval variation observed");
            int quiet=counts.optInt("no large changes in assessed intervals");
            ui.note(more,(group.equals("flagged")?"Flagged":"Unflagged")+" · "+counts.optInt("quality_warnings")
                +" cuff warnings · "+varied+" with interval changes · "+quiet+" without · "
                +(counts.optInt("readings")-varied-quiet)+" unresolved or unmatched",6);
        }
        ui.note(card,"For review only. This can’t explain what caused a flag.",7);
        ui.fold(card,4,"Details",detailed,on->detailed=on).addView(more,ui.full(0));
        var nav=ui.actionLine(report,8,320);
        if(offset>0)ui.shortcut(nav,R.drawable.ic_chevron,"Newer",ACCENT,false,v->select(offset-1));
        if(offset+1<total)ui.shortcut(nav,R.drawable.ic_chevron,"Older",ACCENT,false,v->select(offset+1));
    }
}
