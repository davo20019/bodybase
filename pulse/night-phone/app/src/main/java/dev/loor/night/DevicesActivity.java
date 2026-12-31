package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;
import static dev.loor.night.NightUi.*;

/** Home commands go to the paired tracker. Gym discovery and recording need only this phone. */
@SuppressLint("MissingPermission")
public final class DevicesActivity extends Activity {
    private NightUi u;
    private LinearLayout barSlot,body;
    private ScrollView scroll;
    private TextView status,scanBadge;
    private BluetoothLeScanner scanner;
    private BluetoothGatt probe;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Set<String> found=new HashSet<>();
    private int generation;
    private boolean recording,visible;
    private static final int HEALTH=0,WORKOUT=1;
    private int tab;
    private Runnable backAction=this::finish;
    private final Runnable timeout=()->{disconnect();status.setText("Could not check this machine. Wake it and scan again.");};
    private final Runnable stop=this::stopScan;
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        tab=b!=null?b.getInt("tab"):getIntent().getBooleanExtra("gym",false)?WORKOUT:HEALTH;
        u=new NightUi(this);
        var root=u.stack(false);u.insets(root);
        barSlot=u.stack(false);root.addView(barSlot,u.full(0));
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        body=u.stack(false);scroll.addView(body);u.pad(body,20,10);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,()->backAction.run());
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("tab",tab);super.onSaveInstanceState(out);}
    @SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){backAction.run();}
    @Override protected void onResume(){
        super.onResume();visible=true;
        if(GymService.active)recording=true;
        if(recording)live();
        else devices();
    }
    @Override protected void onPause(){
        visible=false;generation++;stopScan();disconnect();main.removeCallbacks(tick);super.onPause();
    }
    private void page(String title,String text,View trailing,Runnable onBack){
        generation++;stopScan();disconnect();main.removeCallbacks(tick);
        backAction=onBack==null?this::finish:onBack;
        barSlot.removeAllViews();u.topBar(barSlot,title,trailing,backAction);
        body.removeAllViews();scroll.scrollTo(0,0);
        status=u.live(body,4);status.setText(text);
    }
    private TextView button(String name,boolean primary,Runnable action){
        var b=u.button(name,primary);body.addView(b,u.full(10));b.setOnClickListener(v->action.run());return b;
    }
    private TextView stopBtn(String name,boolean solid,Runnable action){
        var b=u.stopButton(name,solid);body.addView(b,u.full(10));b.setOnClickListener(v->action.run());return b;
    }
    private void queue(){
        int count=GymStore.pending(this).length;
        if(count>0){
            u.note(body,count+(count==1?" workout":" workouts")+" saved on this phone. "+
                (PhoneHost.LOCAL?"Not in your history yet.":HomeDevices.paired(this)?"Syncs when your Mac is on Wi-Fi.":"Connect your Mac on Today to sync."),14);
            if(PhoneHost.LOCAL||HomeDevices.paired(this))button("Sync now",false,()->{PressureSync.retry(this);int g=generation;main.postDelayed(()->{if(visible&&generation==g)devices();},1500);});
        }else if("Workout saved".equals(GymService.message))u.note(body,PhoneHost.LOCAL?"Workout saved":"Workout synced to your Mac",14);
    }
    private void gym(){tab=WORKOUT;devices();}
    /** Every device in one place. Health devices open their own screens. Workout equipment is handled here. */
    private void devices(){
        recording=false;
        page("Devices","",u.iconButton(R.drawable.ic_refresh,ACCENT,"Refresh devices",this::devices),this::finish);
        var top=u.stack(false);body.addView(top,0,u.full(0));
        u.tabs(top,0,new String[]{"Health","Workout"},tab,i->{tab=i;devices();});
        if(tab==HEALTH)health();
        else workout();
    }
    private void state(NightUi.Row row,boolean on,boolean broken){
        row.state(!on?"Off":broken?"Fix":"On",on&&broken?WARN:on?ACCENT:SOFT);
    }
    private void health(){
        boolean paired=PhoneHost.LOCAL||HomeDevices.paired(this),allowed=MeterService.allowed(this);
        var list=u.group(body,10);
        u.row(list,R.drawable.ic_health,ACCENT,"Chest ECG",EcgService.enabled(this)?
            "Polar H10 · Automatic ECG on":"Polar H10 · Experimental",
            v->startActivity(new Intent(this,EcgActivity.class)));
        var ring=u.row(list,R.drawable.ic_oxygen,ACCENT,"Pulse oximeter","O2Ring S or Bluetooth PLX",
            v->startActivity(new Intent(this,OximeterActivity.class)));
        if(RingService.enabled(this))state(ring,true,!allowed);
        int[] icons={R.drawable.ic_health,R.drawable.ic_glucose,R.drawable.ic_scale,R.drawable.ic_breath};
        String[] models={"A&D UA-651BLE","Accu-Chek Guide","RENPHO ES-CS20M","ResMed AirSense 11 · Experimental"};
        var rows=new NightUi.Row[models.length];
        for(int i=0;i<rows.length;i++){
            int index=i;
            rows[i]=u.row(list,icons[i],ACCENT,HomeDevices.NAMES[i],models[i],v->{
                if(index==0&&(!paired||Listen.running)){
                    status.setText(Listen.running?"Stop listening before setting up your cuff.":"Connect your Mac on Today to set up your cuff.");return;
                }
                startActivity(new Intent(this,HomeDevices.SCREENS[index]));
            });
        }
        state(rows[0],paired&&(PressureSync.prefs(this).getBoolean("enabled",false)||!CuffService.state.isEmpty()),CuffService.state.isEmpty());
        state(rows[1],MeterService.prefs(this).getBoolean("enabled",false),MeterService.state.isEmpty()||!allowed);
        state(rows[2],ScaleService.prefs(this).getBoolean("enabled",false),ScaleService.state.isEmpty());
        if(AirStore.prefs(this).contains("box"))state(rows[3],AirSchedule.enabled(this),!AirSchedule.permitted(this));
        if(HomeDevices.paired(this))inventory(null,null);
    }
    /** Tells the Mac what this phone has, and shows what the Mac records. */
    private void inventory(TextView msg,LinearLayout list){
        int g=generation;
        new Thread(()->{
            try{
                var state=HomeDevices.request(this,"phone",HomeDevices.inventory(this,null));
                main.post(()->{
                    if(!visible||generation!=g)return;
                    if(list!=null){
                        var rows=state.optJSONArray("devices");
                        if(rows==null){msg.setText("Start BodyReadout on your Mac. Gym workouts work offline.");return;}
                        msg.setText(rows.length()==0?"No home equipment yet.":"Your Mac records these automatically.");
                        for(int i=0;i<rows.length();i++){
                            var d=rows.optJSONObject(i);
                            if(d==null)continue;
                            list.setVisibility(View.VISIBLE);
                            String type=FitnessData.NAMES.getOrDefault(d.optString("kind"),"Equipment");
                            u.row(list,R.drawable.ic_laptop,ACCENT,d.optString("name"),type+" · "+d.optString("status"),v->manage(d));
                        }
                    }
                    int i=Arrays.asList(HomeDevices.ACCESSORIES).indexOf(state.optString("setup"));
                    if(i>=0&&!Listen.running){
                        button("Continue setup · "+HomeDevices.NAMES[i],true,()->{
                            HomeDevices.ack(getApplicationContext(),i);
                            startActivity(new Intent(this,HomeDevices.SCREENS[i]));
                        });
                    }
                });
            }catch(Exception e){main.post(()->{if(g==generation&&msg!=null)msg.setText("Mac offline. You can still record a gym workout.");});}
        }).start();
    }
    private interface Result{void show(JSONObject response)throws JSONException;}
    private void remote(String action,JSONObject args,String progress,Result done){
        page("Home equipment",progress,u.badge("Working",SOFT),this::gym);
        int g=generation;
        new Thread(()->{
            JSONObject reply=null;
            try{reply=HomeDevices.request(this,action,args);}catch(Exception ignored){}
            JSONObject r=reply;
            main.post(()->{
                if(!visible||g!=generation)return;
                if(r!=null&&r.isNull("error")){
                    try{done.show(r);return;}catch(JSONException ignored){}
                }
                status.setText(r!=null?r.optString("error","Refresh your devices and retry."):
                    "Check home Wi-Fi and open BodyReadout on your paired Mac.");
            });
        }).start();
    }
    private void remoteScan(boolean expanded){
        if(!HomeDevices.paired(this)){status.setText("First connect your Mac on Today.");return;}
        var args=new JSONObject();
        try{args.put("expanded",expanded);}catch(JSONException ignored){}
        remote("scan",args,"Scanning near your Mac for 8 seconds…",r->{
            var rows=r.getJSONArray("nearby");
            page("Nearby at home",rows.length()==0?"No equipment found. Wake your machine and try again.":"Tap a device to check compatibility.",
                u.badge(rows.length()==0?"None":rows.length()+" found",rows.length()==0?SOFT:ACCENT),this::gym);
            var list=u.group(body,14);list.setVisibility(View.GONE);
            for(int i=0;i<rows.length();i++){
                var d=rows.getJSONObject(i);
                boolean known=d.optBoolean("known");
                list.setVisibility(View.VISIBLE);
                u.row(list,R.drawable.ic_link,ACCENT,d.optString("name"),d.optString("category")+" · "+d.optString("suffix")+
                    (known?" · Already saved":""),known?null:v->inspect(d));
            }
            button("Scan again",false,()->remoteScan(expanded));
            if(!expanded)button("Show other Bluetooth devices",false,()->remoteScan(true));
        });
    }
    private void inspect(JSONObject d){
        String id=d.optString("id");
        remote("inspect",HomeDevices.args("id",id),"Checking supported data…",r->{
            var types=r.getJSONArray("kinds");
            page("Connect at home","",null,this::gym);
            var name=input(d.optString("name"));
            for(int i=0;i<types.length();i++){
                String kind=types.getString(i);
                button("Connect · "+FitnessData.NAMES.get(kind),true,()->remote("connect",
                    HomeDevices.args("id",id,"kind",kind,"name",name.getText().toString()),"Saving…",v->gym()));
            }
        });
    }
    private EditText input(String value){
        var v=u.field("Device name");v.setSingleLine();v.setText(value);
        v.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        body.addView(v,u.full(12));return v;
    }
    private void manage(JSONObject d){
        String id=d.optString("id"),title=d.optString("name"),st=d.optString("status");
        int color=d.optBoolean("active")?ACCENT:!d.optBoolean("enabled")?WARN:SOFT;
        boolean enabled=d.optBoolean("enabled");
        String action=d.optBoolean("configured")?"Disable":"Forget";
        var more=u.overflow(title,menu->menu.add(action+" device","Your workout history stays on your Mac.",()->{
            var dlg=new AlertDialog.Builder(this).setTitle(action+" ("+title+")?")
                .setMessage("Your workout history will stay on your Mac.").setNegativeButton("Cancel",null)
                .setPositiveButton(action,(x,k)->remote("forget",HomeDevices.args("id",id),"Updating…",r->gym())).create();
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
        }));
        more.setVisibility(enabled&&!d.optBoolean("active")?View.VISIBLE:View.GONE);
        page("Manage device",title+" · "+st,u.beside(u.badge(st.isEmpty()?"Saved":st,color),more),this::gym);
        if(!enabled){
            button("Enable",true,()->remote("enable",HomeDevices.args("id",id),"Enabling…",r->gym()));
        }else{
            var name=input(title);
            button("Save name",true,()->remote("rename",HomeDevices.args("id",id,"name",name.getText().toString()),"Saving…",r->gym()));
        }
    }
    private boolean busy(){return GymService.active&&!GymService.idle();}
    private void updateAutomatic(){
        if(busy()){live();return;}
        if(GymStore.automatic(this).isEmpty()&&!GymService.active){gym();return;}
        try{
            startForegroundService(new Intent(this,GymService.class).putExtra("automatic",true));
            live();
        }catch(RuntimeException e){status.setText("Check Nearby devices access and try again.");}
    }
    private void enableAutomatic(List<GymStore.Machine> machines){
        if(!permissions(()->enableAutomatic(machines)))return;
        if(busy()){live();return;}
        var names=new ArrayList<String>();
        for(var d:machines)names.add(d.name());
        var dlg=new AlertDialog.Builder(this).setTitle("Record automatically at home?")
            .setMessage(String.join(" · ",names)+"\n\nRecording starts when you move. Uses some battery.")
            .setNegativeButton("Cancel",null).setPositiveButton("Start listening",(d,index)->{
                if(busy()){live();return;}
                for(var m:machines)GymStore.setAutomatic(this,m,true);
                updateAutomatic();
            }).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
    }
    private void workout(){
        if(GymService.active)button("View recorder",true,this::live);
        if(GymService.display.recent(SystemClock.elapsedRealtime()))
            u.note(body,GymService.display.name()+" saved · "+GymService.display.time(0),10);
        else if(!GymService.message.isEmpty())u.note(body,GymService.message,10);
        queue();
        var saved=GymStore.saved(this);
        if(!saved.isEmpty()){
            if(PhoneHost.LOCAL){
                var home=new ArrayList<GymStore.Machine>();
                for(var d:saved)if(GymStore.eligible(this,d)&&("bike".equals(d.kind())||"treadmill".equals(d.kind())))home.add(d);
                if(home.size()==2&&!home.get(0).kind().equals(home.get(1).kind())&&!GymStore.automatic(this).containsAll(home))
                    button("Auto-connect bike and treadmill",true,()->enableAutomatic(home));
            }
            u.heading(body,"Remembered equipment",false);
            var group=u.group(body,10);
            for(var d:saved){
                String until=d.mode()==FitnessData.ALWAYS?"Always":("Until "+Latest.when(this,d.last()+FitnessData.WINDOW));
                if(PhoneHost.LOCAL&&GymStore.autoPrefs(this).getBoolean(d.address(),false))until="Automatic";
                u.row(group,R.drawable.ic_link,ACCENT,d.name(),FitnessData.NAMES.get(d.kind())+" · "+until,v->ready(d,true));
            }
        }
        if(PhoneHost.LOCAL){
            var sensors=getSharedPreferences("gym-pulse",0);
            String label=sensors.getString("name",null);
            if(label!=null)u.row(u.group(body,10),R.drawable.ic_health,ACCENT,"Pulse during workouts",label,v->{
                var dlg=new AlertDialog.Builder(this).setTitle("Forget "+label+"?").setMessage("Workouts won’t use this pulse sensor.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Forget",(x,k)->{sensors.edit().clear().apply();devices();}).create();
                dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
            });
        }
        boolean paired=HomeDevices.paired(this);
        var actions=u.actionLine(body,12,350);
        action(actions,"Connect machine",PhoneHost.LOCAL?"Connect machine or pulse sensor":"Connect new device",true,()->scan(false));
        if(paired)action(actions,PhoneHost.LOCAL?"Add on desktop":"Add at home",
            PhoneHost.LOCAL?"Add equipment on desktop":"Add home equipment",false,()->remoteScan(false));
        if(PhoneHost.LOCAL&&!paired)return;
        u.heading(body,"Home equipment",false);
        var msg=u.note(body,paired?"Checking your Mac…":"Connect your Mac on Today first.",6);
        var list=u.group(body,10);list.setVisibility(View.GONE);
        if(paired)inventory(msg,list);
    }
    private void action(LinearLayout line,String label,String spoken,boolean primary,Runnable run){
        var b=u.button(label,primary);b.setContentDescription(spoken);b.setOnClickListener(v->run.run());
        boolean across=line.getOrientation()==LinearLayout.HORIZONTAL,first=line.getChildCount()==0;
        var lp=across?new LinearLayout.LayoutParams(0,-1,1):u.full(first?0:8);
        if(across&&!first)lp.leftMargin=u.dp(10);
        line.addView(b,lp);
    }
    private void ready(GymStore.Machine d,boolean known){
        boolean auto=PhoneHost.LOCAL&&GymStore.autoPrefs(this).getBoolean(d.address(),false);
        boolean desktop=PhoneHost.LOCAL&&getSharedPreferences("gym-desktop",0).getBoolean(d.address(),false);
        boolean disabled=known&&PhoneHost.LOCAL&&getSharedPreferences("gym-disabled",0).getBoolean(d.address(),false);
        String badgeLabel=auto?"Automatic":desktop?"Computer":disabled?"Disabled":FitnessData.NAMES.get(d.kind());
        int badgeColor=disabled?WARN:auto?ACCENT:SOFT;
        var more=u.overflow(d.name(),menu->{
            if(PhoneHost.LOCAL){
                menu.add("Rename machine","",()->rename(d));
                if(!disabled)menu.add("Disable machine","It won’t record until you enable it.",()->{
                    getSharedPreferences("gym-disabled",0).edit().putBoolean(d.address(),true).apply();gym();
                });
            }
            menu.add("Forget device","Saved workouts stay.",()->{GymStore.forget(this,d.address());gym();});
        });
        more.setVisibility(known&&!auto&&!desktop?View.VISIBLE:View.GONE);
        page(d.name(),FitnessData.NAMES.get(d.kind())+" · "+suffix(d.address()),
            u.beside(u.badge(badgeLabel,badgeColor),more),this::gym);
        if(busy()){live();return;}
        if(auto){
            status.setText(FitnessData.NAMES.get(d.kind())+" · Automatic recording enabled");
            button("View recorder",true,()->{GymService.restore(this);live();});
            stopBtn("Turn off for this machine",false,()->{
                if(busy()){live();return;}
                GymStore.setAutomatic(this,d,false);
                updateAutomatic();
            });
            return;
        }
        if(PhoneHost.LOCAL){
            var recorders=getSharedPreferences("gym-desktop",0);
            u.note(body,desktop?"Recorded by your computer":"Recorded by this phone",10);
            button(desktop?"Record on this phone":"Record on my computer",false,()->{
                if(busy()){status.setText("Finish the workout first.");return;}
                var dlg=new android.app.AlertDialog.Builder(this).setTitle("Change recorder?")
                    .setMessage(desktop?"First remove this machine from BodyReadout on your computer. Two recorders can’t share it.":"This phone will stop recording this machine. Then add it in BodyReadout on your computer.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Confirm",(dialog,i)->{
                        if(busy())return;
                        if(!known)GymStore.remember(this,new GymStore.Machine(d.address(),d.name(),d.kind(),FitnessData.ALWAYS,System.currentTimeMillis()),System.currentTimeMillis());
                        recorders.edit().putBoolean(d.address(),!desktop).apply();
                        gym();
                    }).create();
                dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
            });
            if(desktop)return;
        }
        if(disabled)button("Enable machine",true,()->{
            getSharedPreferences("gym-disabled",0).edit().putBoolean(d.address(),false).apply();gym();
        });
        u.heading(body,"Remember this machine",false);
        String[] names={"Just this workout","48 hours after each workout","Always on this phone"};
        int[] mode={d.mode()};
        var pick=button(names[mode[0]],false,()->{});
        pick.setOnClickListener(v->u.choose("Remember this machine",names,null,mode[0],n->{mode[0]=n;pick.setText(names[n]);}));
        button("Start workout",true,()->start(d,known,mode[0]));
        if(PhoneHost.LOCAL&&GymStore.eligible(this,d))
            button("Record automatically at home",false,()->enableAutomatic(List.of(d)));
    }
    private void rename(GymStore.Machine d){
        var wrap=u.stack(false);u.pad(wrap,20,8);
        var label=u.field("Equipment name");label.setText(d.name());label.setSingleLine();
        wrap.addView(label,u.full(0));
        var dlg=new AlertDialog.Builder(this).setTitle("Equipment name").setView(wrap)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",(dialog,i)->{
                String next=label.getText().toString().trim();
                if(next.isEmpty()||next.length()>64){status.setText("Use a name up to 64 characters.");return;}
                GymStore.remember(this,new GymStore.Machine(d.address(),next,d.kind(),d.mode(),d.last()),d.last());
                gym();
            }).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
    }
    private void start(GymStore.Machine d,boolean known,int mode){
        if(PhoneHost.LOCAL&&getSharedPreferences("gym-disabled",0).getBoolean(d.address(),false)){
            status.setText("Enable this machine first.");return;
        }
        if(!permissions(()->start(d,known,mode)))return;
        if(busy()){live();return;}
        if(known&&!FitnessData.remembered(d.mode(),d.last(),System.currentTimeMillis())){
            gym();status.setText("This saved machine expired. Scan again.");return;
        }
        try{
            startForegroundService(new Intent(this,GymService.class).putExtra("address",d.address())
                .putExtra("kind",d.kind()).putExtra("name",d.name()).putExtra("mode",mode));
            recording=true;live();
        }catch(RuntimeException e){status.setText("Check Nearby devices access and try again.");}
    }
    /** A big number with its name underneath, readable from the saddle. */
    private final class Tile {
        final dev.loor.brand.Digits digits=u.digits(46,SEGMENT);
        final TextView label=u.text("",SMALL+1,GLASS_INK,true);
        final LinearLayout box=u.stack(false);
        Tile(LinearLayout line,String name){
            box.addView(digits,u.size(-2,-2));label.setText(name);box.addView(label,u.full(6));
            var lp=line.getOrientation()==LinearLayout.HORIZONTAL?new LinearLayout.LayoutParams(0,-2,1):u.full(line.getChildCount()==0?0:16);
            line.addView(box,lp);
        }
        void show(String value){digits.set(value);box.setContentDescription(label.getText()+". "+(value.equals("--")?"No reading":value));}
    }
    private void live(){
        recording=true;
        var liveBadge=u.badge("Starting",SOFT);
        page("Workout","",liveBadge,this::gym);
        var display=GymService.display;
        var panel=u.glass(body,10);u.pad(panel,16,14);
        var clock=u.digits(64,SEGMENT);
        panel.addView(clock,u.size(-2,-2));
        panel.addView(u.text("Time",SMALL+1,GLASS_INK,true),u.full(6));
        var tiles=u.actionLine(panel,16,320);
        var heart=new Tile(tiles,"Heart rate · bpm");
        var output=new Tile(tiles,"");
        var metrics=u.text("",BODY,GLASS_INK,true);
        panel.addView(metrics,u.full(16));
        var trend=new WorkoutTrend(this);
        panel.addView(trend,u.size(-1,u.dp(80)));
        var legend=u.text("",SMALL,GLASS_INK,false);
        panel.addView(legend,u.full(4));
        var note=u.note(body,"",14);
        var manage=button("Manage equipment",false,this::gym);
        manage.setVisibility(View.GONE);
        var end=stopBtn("Finish workout",true,()->startService(new Intent(this,GymService.class).setAction(GymService.FINISH)));
        tick=new Runnable(){public void run(){
            if(!visible)return;
            if(!GymService.active){gym();return;}
            long now=SystemClock.elapsedRealtime();
            String label=display.live()?display.name():GymService.message;
            if(display.recent(now))label=display.name()+" saved · "+display.time(now)+"\n"+label;
            u.set(status,label);
            if(display.live()){
                String st=display.status(now);
                u.styleBadge(liveBadge,st,"Recording".equals(st)?ACCENT:WARN);
            }else if(GymService.automatic){
                u.styleBadge(liveBadge,"Listening",ACCENT);
            }else{
                u.styleBadge(liveBadge,"Starting",SOFT);
            }
            panel.setVisibility(display.live()?View.VISIBLE:View.GONE);
            if(display.live()){
                String elapsed=display.time(now);
                clock.set(elapsed);clock.setContentDescription("Elapsed "+elapsed);
                heart.show(display.heart(now));
                u.set(output.label,display.outputLabel());output.show(display.output(now));
                u.set(metrics,display.extras(now));
                metrics.setVisibility(metrics.length()==0?View.GONE:View.VISIBLE);
                boolean plotted=trend.update(display,now);
                trend.setVisibility(plotted?View.VISIBLE:View.GONE);
                legend.setVisibility(plotted?View.VISIBLE:View.GONE);
                if(plotted)u.set(legend,display.unit()+" · Last minute");
            }
            u.set(note,display.live()&&display.status(now).equals("Recording")?GymService.coach:"");
            note.setVisibility(note.length()>0?View.VISIBLE:View.GONE);
            manage.setVisibility(GymService.idle()?View.VISIBLE:View.GONE);
            u.set(end,GymService.automatic?"Stop automatic recording":"Finish workout");
            end.setEnabled(!GymService.message.startsWith("Saving"));
            main.postDelayed(this,750);
        }};
        main.postDelayed(tick,400);
    }
    private Runnable tick=()->{};
    private Runnable afterPermission;
    /** Picks up what you were doing once Android's question is answered. */
    private boolean permissions(Runnable resume){
        if(MeterService.allowed(this))return true;
        afterPermission=resume;
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},51);
        return false;
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] grants){
        super.onRequestPermissionsResult(code,p,grants);
        if(code==51)main.post(()->{
            var next=afterPermission;afterPermission=null;
            if(!visible)return;
            if(!MeterService.allowed(this))status.setText("Allow Nearby devices in Android settings.");
            else if(next!=null)next.run();
        });
    }
    private String suffix(String address){return address.substring(Math.max(0,address.length()-5));}
    private void scan(boolean expanded){
        if(!permissions(()->scan(expanded)))return;
        scanBadge=u.badge("Scanning",ACCENT);
        page("Nearby equipment","Scanning near this phone…",scanBadge,this::gym);
        var group=u.group(body,12);group.setVisibility(View.GONE);
        found.clear();
        int g=generation;
        var callback=new ScanCallback(){
            @Override public void onScanResult(int type,ScanResult result){
                if(scanner==null||generation!=g||!result.isConnectable())return;
                var dev=result.getDevice();var record=result.getScanRecord();
                if(record==null)return;
                var uuids=record.getServiceUuids();
                boolean ftms=DeviceEndpoint.advertised(uuids,false);
                String name=record.getDeviceName();
                boolean hr=PhoneHost.LOCAL&&DeviceEndpoint.advertised(uuids,true);
                if(!hr&&!ftms&&(!expanded||name==null)||!found.add(dev.getAddress()))return;
                String title=name==null?(hr?"Pulse sensor":"Fitness machine"):name;
                group.setVisibility(View.VISIBLE);
                u.row(group,R.drawable.ic_link,ACCENT,title,(ftms?"Fitness machine":hr?"Heart rate":"Check support")+" · "+suffix(dev.getAddress()),
                    v->check(dev,title));
            }
            @Override public void onScanFailed(int error){if(g==generation){stopScan();status.setText("Scan unavailable. Wait a moment and retry.");}}
        };
        scanCallback=callback;
        try{
            var adapter=getSystemService(BluetoothManager.class).getAdapter();
            scanner=adapter.getBluetoothLeScanner();
            scanner.startScan(callback);main.postDelayed(stop,10000);
        }catch(RuntimeException e){stopScan();status.setText("Turn on Bluetooth and allow Nearby devices.");}
        button("Scan again",false,()->scan(expanded));
        if(!expanded)button("Show other Bluetooth devices",false,()->scan(true));
    }
    private ScanCallback scanCallback;
    private void stopScan(){
        main.removeCallbacks(stop);
        if(scanner==null)return;
        try{scanner.stopScan(scanCallback);}catch(RuntimeException ignored){}
        scanner=null;
        if(scanBadge!=null)u.styleBadge(scanBadge,found.isEmpty()?"Done":found.size()+" found",found.isEmpty()?SOFT:ACCENT);
        status.setText(found.isEmpty()?"No equipment found. Wake the machine and try again.":"");
    }
    private void disconnect(){
        main.removeCallbacks(timeout);var old=probe;probe=null;
        if(old!=null)try{old.close();}catch(RuntimeException ignored){}
    }
    private void check(BluetoothDevice device,String name){
        page("Check equipment","Checking "+name+"…",u.badge("Checking",ACCENT),this::gym);
        var callbacks=new BluetoothGattCallback(){
            @Override public void onConnectionStateChange(BluetoothGatt g,int result,int next){
                if(g!=probe)return;
                try{if(result==0&&next==BluetoothProfile.STATE_CONNECTED&&g.discoverServices())return;}
                catch(RuntimeException ignored){}
                timeout.run();
            }
            @Override public void onServicesDiscovered(BluetoothGatt g,int result){
                if(g!=probe)return;
                var matches=new ArrayList<String>();
                if(result==0)for(String kind:FitnessData.MACHINES)
                    if(DeviceEndpoint.find(g,kind)!=null)matches.add(kind);
                boolean bpm=result==0&&PhoneHost.LOCAL&&DeviceEndpoint.find(g,"heart_rate")!=null;
                disconnect();
                if(matches.isEmpty()&&bpm){
                    page("Heart rate",name+" · "+suffix(device.getAddress()),
                        u.badge("Sensor",ACCENT),DevicesActivity.this::gym);
                    u.note(body,"Available RR intervals are saved under Chest ECG during workouts.",8);
                    button("Use this sensor",true,()->{
                        getSharedPreferences("gym-pulse",0).edit().putString("address",device.getAddress()).putString("name",name).apply();
                        gym();
                    });
                    return;
                }
                if(matches.isEmpty()){status.setText("No supported fitness data found. Check Bluetooth sharing on the machine.");return;}
                page("Choose equipment",name+" · "+suffix(device.getAddress()),null,DevicesActivity.this::gym);
                for(String kind:matches){
                    var d=new GymStore.Machine(device.getAddress(),name,kind,FitnessData.TWO_DAYS,0);
                    if(matches.size()==1){ready(d,false);return;}
                    button(FitnessData.NAMES.get(kind),false,()->ready(d,false));
                }
            }
        };
        try{
            probe=device.connectGatt(this,false,callbacks,BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,main);
            main.postDelayed(timeout,18000);
        }catch(RuntimeException e){timeout.run();}
    }
}
