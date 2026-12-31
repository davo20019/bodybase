package dev.loor.night;

import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.json.*;
import static dev.loor.night.NightUi.*;

/** Refresh from original records while the cuff screen is visible. Never collect a second time. */
final class CuffRingPanel {
    private final NightUi ui;
    private final LinearLayout panel;
    private int offset, generation, revision;
    private long delivered, nextCheck;
    private boolean loading;
    private String previous;
    private long promptUntil;

    CuffRingPanel(NightUi ui,LinearLayout body){
        this.ui=ui;
        panel=ui.stack(false);
        body.addView(panel,ui.full(0));
    }
    void pause(){
        generation++;
        loading=false;
        nextCheck=0;
    }
    void promptsChanged(){previous=null;pause();refresh();}
    private boolean visible(){
        try{return !PhoneHost.paused(ui.a)&&!GuestMode.get(ui.a).state().active();}
        catch(RuntimeException unavailable){return false;}
    }
    void refresh(){
        if(!visible()){
            pause();
            panel.setVisibility(View.GONE);
            previous=null;
            return;
        }
        if(loading)return;
        long last=PressureSync.prefs(ui.a).getLong("delivered",0);
        if(last!=delivered){offset=0;delivered=last;}
        else if(revision==RingService.revision&&SystemClock.elapsedRealtime()<nextCheck)return;
        revision=RingService.revision;
        loading=true;
        int ticket=++generation;
        String requested=Integer.toString(offset);
        new Thread(()->{
            String report;
            try{report=PhoneHost.call(ui.a,"cuff_ring_comparison",requested);}
            catch(RuntimeException unavailable){report=null;}
            String response=report;
            ui.a.runOnUiThread(()->{
                if(ticket!=generation||ui.a.isDestroyed()||ui.a.isFinishing())return;
                loading=false;
                if(!visible()){panel.setVisibility(View.GONE);previous=null;return;}
                panel.setVisibility(View.VISIBLE);
                nextCheck=SystemClock.elapsedRealtime()+5000;
                if(response!=null&&response.equals(previous)&&
                    (promptUntil==0||System.currentTimeMillis()<promptUntil))return;
                try{
                    if(response==null)throw new JSONException("No response");
                    render(new JSONObject(response));
                    previous=response;
                }catch(JSONException|RuntimeException bad){
                    previous=null;
                    panel.removeAllViews();
                    ui.note(panel,"Couldn’t load ring comparisons. Retrying…",10);
                }
            });
        },"cuff-comparison").start();
    }
    private void navigate(int selected){
        pause();
        offset=selected;
        refresh();
    }
    private static String number(double n){
        return n==Math.rint(n)?Integer.toString((int)n):String.format(Locale.getDefault(),"%.1f",n);
    }
    private static String metric(JSONObject data,String title,String unit)throws JSONException{
        int seconds=data.getInt("seconds");
        if(seconds==0)return title+" · No readings";
        String range=data.getInt("low")==data.getInt("high")?"":" ("+data.getInt("low")+"–"+data.getInt("high")+")";
        return title+" "+number(data.getDouble("average"))+unit+range+" · "+seconds+"/60 s";
    }
    private void render(JSONObject result)throws JSONException{
        panel.removeAllViews();
        promptUntil=0;
        ui.heading(panel,"Ring comparison",false);
        int total=result.getInt("total");
        if(result.getInt("unreadable_cuff_files")>0||result.getInt("unreadable_ring_files")>0)
            ui.note(panel,"Some records couldn’t be read.",6);
        if(total==0){
            ui.note(panel,"Nothing to compare yet",6);
            nextCheck=SystemClock.elapsedRealtime()+60000;
            return;
        }
        if(result.isNull("cuff")){offset=0;nextCheck=0;return;}
        var cuff=result.getJSONObject("cuff");
        var zone=ZoneId.systemDefault();
        var clock=DateTimeFormatter.ofPattern("HH:mm:ss",Locale.getDefault()).withZone(zone);
        var date=DateTimeFormatter.ofPattern("MMM d, uuuu · HH:mm:ss z",Locale.getDefault()).withZone(zone);
        var card=ui.group(panel,10);
        ui.pad(card,16,14);
        card.addView(ui.text("Irregular pulse flag · "+(offset+1)+" of "+total,BODY,INK,true));
        ui.note(card,date.format(Instant.parse(cuff.getString("at"))),4);
        String pressure=cuff.getInt("systolic")+"/"+cuff.getInt("diastolic")+" mmHg";
        card.addView(ui.text(pressure+(cuff.isNull("pulse")?"":" · "+cuff.getInt("pulse")+" bpm"),SECTION,INK,true),ui.full(6));
        long when=Instant.parse(cuff.getString("at")).toEpochMilli();
        long age=System.currentTimeMillis()-when;
        JSONObject ecg=result.optJSONObject("ecg");
        if(ecg!=null){
            ui.divider(card,10);
            card.addView(ui.text("Watch ECG saved",BODY,INK,true),ui.full(8));
            ui.note(card,date.format(Instant.ofEpochMilli(ecg.getLong("at"))),3);
            String id=ecg.getString("recording_id");
            var open=ui.button("View ECG waveform",false);
            open.setOnClickListener(v->{if(visible())PhoneHost.openEcg(ui.a,id);});
            card.addView(open,ui.full(8));
        }else if(result.optBoolean("ecg_error")){
            ui.note(card,"Couldn’t check the linked ECG. Retrying…",8);
        }else if(offset==0&&age>=0&&age<120000&&PressureSync.prefs(ui.a).getBoolean("watchEcg",true)){
            promptUntil=when+120000;
            ui.note(card,"If seated and safe, touch the watch’s upper key lightly when it prompts you.",8);
        }
        if(total>1){
            var actions=ui.actionLine(panel,10,340);
            if(offset>0)ui.shortcut(actions,R.drawable.ic_chevron,"Newer flag",ACCENT,false,v->navigate(offset-1));
            if(offset+1<total)ui.shortcut(actions,R.drawable.ic_chevron,"Older flag",ACCENT,false,v->navigate(offset+1));
        }
        var spans=result.getJSONArray("windows");
        boolean unfinished=false;
        var table=ui.group(panel,10);
        for(int i=0;i<spans.length();i++){
            var w=spans.getJSONObject(i);
            if(i>0)ui.divider(table,0);
            var row=ui.stack(false);
            ui.pad(row,16,10);
            table.addView(row,ui.full(0));
            String label=switch(w.getString("phase")){
                case "before" -> "Before";
                case "near" -> "Near cuff time";
                default -> "After";
            };
            String range=clock.format(Instant.parse(w.getString("start")))+" – "+
                clock.format(Instant.parse(w.getString("end_exclusive")));
            var top=ui.stack(ui.roomy());row.addView(top,ui.full(0));
            top.addView(ui.text(label,BODY,INK,true),ui.roomy()?new LinearLayout.LayoutParams(0,-2,1):ui.full(0));
            top.addView(ui.text(range,SMALL,SOFT,false),ui.size(-2,-2));
            String state=w.getString("state");
            unfinished|=!state.equals("elapsed");
            if(state.equals("pending")){ui.note(row,"Waiting for this minute",5);continue;}
            var pulse=w.getJSONObject("pulse_bpm");
            var oxygen=w.getJSONObject("spo2_pct");
            if(oxygen.getInt("seconds")+pulse.getInt("seconds")>0){
                row.addView(ui.text(metric(pulse,"Pulse"," bpm"),SMALL+1,INK,false),ui.full(7));
                row.addView(ui.text(metric(oxygen,"SpO₂","%"),SMALL+1,INK,false),ui.full(3));
            }else if(state.equals("elapsed"))ui.note(row,"No ring data for this minute",6);
            if(state.equals("collecting"))ui.note(row,"Minute in progress",6);
        }
        if(!unfinished)nextCheck=SystemClock.elapsedRealtime()+60000;
        if(promptUntil!=0)nextCheck=Math.min(nextCheck,SystemClock.elapsedRealtime()+5000);
    }
}
