package dev.loor.night;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.Toast;
import static dev.loor.night.NightUi.*;

/** The same switch controls both devices, independently of pairing and manual pauses. */
final class GuestControl {
    private final NightUi ui;
    private final NightUi.Row row;
    private final GuestMode mode;
    private GuestMode.State shown;
    private final LinearLayout group;
    private final boolean banner,brief;

    GuestControl(NightUi ui,LinearLayout body){this(ui,body,false);}
    /** A banner stays out of the way until Guest Mode is on or its state can't be read. */
    GuestControl(NightUi ui,LinearLayout body,boolean banner){
        this(ui,ui.group(body,10),banner,false);
    }
    /** One line in an existing list. */
    static GuestControl listed(NightUi ui,LinearLayout group){return new GuestControl(ui,group,false,true);}
    private GuestControl(NightUi ui,LinearLayout group,boolean banner,boolean brief){
        this.ui=ui;
        this.banner=banner;this.brief=brief;
        mode=GuestMode.get(ui.a);
        this.group=group;
        row=ui.row(group,R.drawable.ic_shield,ACCENT,"Guest Mode","",v->prompt());
        refresh();
    }
    void refresh(){
        try{
            var state=mode.state();
            if(state.equals(shown))return;
            shown=state;
            if(banner)group.setVisibility(state.active()?android.view.View.VISIBLE:android.view.View.GONE);
            row.state(state.active()?banner?"End":"On":"Off",state.active()?WARN:SOFT);
            row.subtitle(state.active()?"Cuff and scale readings are not saved":brief?"":"Share the cuff and scale");
        }catch(RuntimeException e){
            shown=null;
            if(banner)group.setVisibility(android.view.View.VISIBLE);
            row.state("Fix",WARN);
            row.subtitle("Phone storage can’t be read. Cuff and scale imports are blocked.");
        }
    }
    private void prompt(){
        refresh();
        var expected=shown;
        if(expected==null)return;
        boolean on=expected.active();
        new AlertDialog.Builder(ui.a)
            .setTitle(on?"End Guest Mode?":"Start Guest Mode?")
            .setMessage(on?
                "Wait until the cuff has finished and the scale display is off.":
                "Cuff and scale readings won’t be saved until you end it. Set the cuff’s clock correctly first. Afterward you’ll confirm each weigh-in.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton(on?"End Guest Mode":"Start Guest Mode",(dialog,which)->{
                try{
                    mode.change(expected,System.currentTimeMillis());
                    if(on)EcgService.restore(ui.a);
                    else ui.a.stopService(new android.content.Intent(ui.a,EcgService.class));
                    if(!on)CuffSession.cancel(ui.a);
                    Toast.makeText(ui.a,on?"Guest Mode ended":"Guest Mode is on",Toast.LENGTH_SHORT).show();
                }catch(RuntimeException e){
                    Toast.makeText(ui.a,"Couldn’t change Guest Mode. Check its status before measuring.",Toast.LENGTH_LONG).show();
                }
                refresh();
            }).show();
    }
}
