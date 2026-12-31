package dev.loor.night;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.Consumer;

/** New grants start empty. Edits start with exactly the saved permissions. */
final class AssistantAccessDialog extends Dialog {
    private final NightUi ui;
    private final boolean trusted;
    private final Set<String> original;
    private final Consumer<String> share;
    private final LinkedHashMap<String,CheckBox> choices=new LinkedHashMap<>();
    private final TextView count,clear,start;
    private final LinearLayout presets;
    private static final String[] PRESETS={"Summaries","Detailed","Custom"};
    // Presets only ever tick read-only reports. Changes always need their own tap.
    private static final Set<String> SUMMARIES=Set.of("analysis","glucose","home","sleep","training","meals");
    private boolean custom;
    private static final java.util.Map<String,String> NAMES=java.util.Map.ofEntries(
        java.util.Map.entry("analysis","Daily calculations"),java.util.Map.entry("glucose","Blood sugar"),
        java.util.Map.entry("home","Blood pressure and weight"),java.util.Map.entry("sleep","Sleep"),
        java.util.Map.entry("training","Workouts"),java.util.Map.entry("meals","Meals"),
        java.util.Map.entry("usage","Phone use"),java.util.Map.entry("raw","Raw watch and ring readings"),
        java.util.Map.entry("cardiac_sensors","Chest ECG and RR intervals"),
        java.util.Map.entry("live","Live workout"),java.util.Map.entry("oximeter","Live oximeter"),
        java.util.Map.entry("ring_coverage","Ring coverage"),java.util.Map.entry("cuff_ring","Cuff comparisons"),
        java.util.Map.entry("arrivals","Data arrival times"),java.util.Map.entry("coach","Workout messages"),
        java.util.Map.entry("meal_agent","Meal analysis"),java.util.Map.entry("display","Workout screen"));
    /** Permission names as people read them. */
    static String names(String groups){
        var words=new java.util.ArrayList<String>();
        for(String key:groups.replace("trust:","").split(","))words.add(NAMES.getOrDefault(key.trim(),"Other data"));
        return String.join(", ",words);
    }

    AssistantAccessDialog(NightUi ui,boolean trusted,Consumer<String> share){
        this(ui,trusted,null,share);
    }

    AssistantAccessDialog(NightUi ui,boolean trusted,Set<String> original,Consumer<String> share){
        super(ui.a);
        this.original=original;
        this.ui=ui;
        this.trusted=trusted;
        this.share=share;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        var root=ui.stack(false);
        var scroll=new ScrollView(ui.a);
        var list=ui.stack(false);
        list.setPadding(ui.dp(18),ui.dp(10),ui.dp(18),ui.dp(14));
        scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));

        ui.heading(list,original!=null?"Edit permissions":trusted?"Trust a Mac":"Assistant access",true);
        ui.note(list,original!=null?
            "Applies to every assistant on this Mac until you change it. They can send results to their providers.":
            trusted?
            "Read only, until you revoke it. Assistants on this Mac can send results to their providers.":
            "Access lasts 15 minutes. Your assistant may send data to its cloud provider.",6);
        presets=ui.stack(false);
        list.addView(presets,ui.full(14));
        var header=ui.actionLine(list,8,360);
        boolean compact=header.getOrientation()==LinearLayout.VERTICAL;
        count=ui.text("",NightUi.SMALL,NightUi.SOFT,true);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(count,compact?ui.full(0):new LinearLayout.LayoutParams(0,-2,1));
        var actions=ui.stack(true);
        header.addView(actions,compact?ui.full(0):ui.size(-2,-2));
        clear=action(actions,"Clear all");

        var reports=section(list,"Read only");
        option(reports,"analysis","Daily calculations");
        option(reports,"glucose","Blood sugar");
        option(reports,"home","Blood pressure, cuff flags and weight");
        option(reports,"sleep","Sleep, snoring, morning notes and oxygen");
        option(reports,"training","Workout history");
        option(reports,"meals","Meals and glucose");
        option(reports,"usage","Phone use and app names");
        option(reports,"raw","Raw watch, heartbeat and O2Ring readings");
        option(reports,"cardiac_sensors","Chest ECG and Bluetooth RR intervals");
        option(reports,"live","Live workout and recent comparisons");
        option(reports,"oximeter","Live oximeter");
        option(reports,"ring_coverage","Ring coverage");
        option(reports,"cuff_ring","Flagged blood pressure next to ring readings");
        option(reports,"arrivals","Data arrival times");

        if(!trusted || original!=null){
            var changes=section(list,"Can make changes");
            option(changes,"coach","Post workout messages others may see");
            option(changes,"meal_agent","Read meal photos and notes, and save estimates");
        }

        var footer=ui.stack(true);
        ui.pad(footer,18,12);
        root.addView(footer,ui.full(0));
        var cancel=ui.button("Cancel",false);
        cancel.setOnClickListener(v->cancel());
        footer.addView(cancel,ui.size(-2,-2));
        start=ui.button(original!=null?"Save changes":trusted?"Pair Mac":"Start session",true);
        start.setOnClickListener(v->review());
        if(compact){
            ui.pad(cancel,10,10);
            ui.pad(start,10,10);
        }
        var lp=new LinearLayout.LayoutParams(0,-2,1);
        lp.leftMargin=ui.dp(12);
        footer.addView(start,lp);
        refresh();
        setContentView(root);
        Window w=getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        w.setBackgroundDrawable(ui.round(NightUi.BG,24));
        w.setGravity(Gravity.BOTTOM);
        w.setDimAmount(.65f);
        w.setLayout(-1,-2);
    }

    private TextView action(LinearLayout row,String label){
        var button=ui.text(label,NightUi.BODY,NightUi.ACCENT,true);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(ui.dp(48));
        ui.pad(button,10,6);
        ui.asButton(button);
        ui.ripple(button,Color.TRANSPARENT,12);
        button.setOnClickListener(v->{
            choices.values().forEach(box->box.setChecked(false));
            custom=false;
            refresh();
        });
        row.addView(button,new LinearLayout.LayoutParams(-2,-2,1));
        return button;
    }

    private LinearLayout section(LinearLayout parent,String label){
        var title=ui.text(label,NightUi.BODY,NightUi.INK,true);
        title.setAccessibilityHeading(true);
        parent.addView(title,ui.full(12));
        return ui.group(parent,8);
    }

    private void option(LinearLayout group,String key,String label){
        if(group.getChildCount()>0)ui.divider(group);
        var box=new CheckBox(ui.a);
        box.setText(label);
        box.setTextColor(NightUi.INK);
        box.setTextSize(NightUi.BODY);
        box.setTypeface(ui.face(false));
        box.setMinHeight(ui.dp(52));
        ui.pad(box,12,10);
        box.setChecked(original!=null&&original.contains(key));
        box.setOnClickListener(v->refresh());
        group.addView(box,ui.full(0));
        choices.put(key,box);
    }

    static boolean sensitive(String key){
        return key.equals("coach")||key.equals("meal_agent");
    }

    private void refresh(){
        var selected=new java.util.HashSet<String>();
        choices.forEach((key,box)->{if(box.isChecked())selected.add(key);});
        ui.set(count,selected.size()+" of "+choices.size()+" selected");
        var reports=new java.util.HashSet<>(selected);
        reports.removeIf(AssistantAccessDialog::sensitive);
        var everything=new java.util.HashSet<>(choices.keySet());
        everything.removeIf(AssistantAccessDialog::sensitive);
        int preset=custom?2:reports.isEmpty()?-1:reports.equals(SUMMARIES)?0:reports.equals(everything)?1:2;
        presets.removeAllViews();
        ui.tabs(presets,0,PRESETS,preset,index->{
            custom=index==2;
            if(index<2)choices.forEach((key,box)->{
                if(!sensitive(key))box.setChecked(index==1||SUMMARIES.contains(key));
            });
            refresh();
        });
        clear.setEnabled(!selected.isEmpty());
        start.setEnabled(!selected.isEmpty()&&!selected.equals(original));
        for(var button:new TextView[]{clear,start})button.setAlpha(button.isEnabled()?1f:.45f);
    }

    private void review(){
        var selected=new java.util.ArrayList<String>();
        choices.forEach((key,box)->{if(box.isChecked())selected.add(key);});
        if(selected.isEmpty())return;
        String groups=String.join(",",selected);
        boolean coach=selected.contains("coach"),meals=selected.contains("meal_agent");
        if(!coach&&!meals){accept(groups);return;}
        new AlertDialog.Builder(ui.a).setTitle(original!=null?"Allow ongoing access?":"Allow changes from this computer?")
            .setMessage((original!=null?"Every assistant enabled on this Mac will have these permissions until you change or revoke them.\n\n":"")
                +(coach?"Workout messages may appear on a public display.":"")
                +(coach&&meals?"\n\n":"")
                +(meals?"Assistants can send pending meal photos and shared notes to their providers and save nutrition estimates. An assistant must run the analysis.":""))
            .setPositiveButton(original!=null?"Allow and save":"Allow this session",(d,i)->accept(groups))
            .setNegativeButton("Go back",null).show();
    }

    private void accept(String groups){
        dismiss();
        share.accept(trusted&&original==null?"trust:"+groups:groups);
    }
}
