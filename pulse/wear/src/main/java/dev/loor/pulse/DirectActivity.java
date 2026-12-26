package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.samsung.android.service.health.tracking.*;
import com.samsung.android.service.health.tracking.data.*;
import org.json.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import static com.samsung.android.service.health.tracking.data.HealthTrackerType.*;

/** Explicit, foreground-only developer measurements. No automatic restart or overnight polling. */
public final class DirectActivity extends Activity {
    static boolean busy;
    private static final int MINT=0xff82f0cd,WHITE=0xffeef7ff,GRAY=0xffb0c3d2;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private static final ExecutorService disk=Executors.newSingleThreadExecutor();
    private final List<HealthTracker> attached=new ArrayList<>();
    private final Set<HealthTrackerType> supported=new HashSet<>();
    private HealthTrackingService service;
    private LinearLayout panel;
    private ScrollView scroll;
    private TextView title,detail;
    private int width,run,seconds;
    private boolean resumed,connected,reading,saving;
    private String mode="",waiting="";
    private long started,elapsed;
    private JSONArray sensors;
    private StringBuilder records;
    private File saved;
    private String result,problem;
    private int samples,lead=-1;
    private long lastLead,startingSync;
    private Button retryButton;
    private int px(double n){return (int)Math.round(width*n);}
    private TextView text(String s,double font,int color){
        TextView v=new TextView(this);
        v.setTextSize(0,px(font));v.setTextColor(color);v.setGravity(Gravity.CENTER);
        v.setText(s);v.setPadding(0,px(.012),0,px(.012));
        panel.addView(v,new LinearLayout.LayoutParams(-1,-2));
        return v;
    }
    private Button button(String s,boolean primary,Runnable f){
        Button b=new Button(this);b.setAllCaps(false);b.setText(s);
        b.setPadding(0,0,0,0);b.setTextSize(0,px(.061));
        b.setTextColor(primary?0xff071e21:MINT);
        GradientDrawable bg=new GradientDrawable();bg.setColor(primary?MINT:0xff193538);
        bg.setCornerRadius(width);b.setBackground(bg);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,px(.18));lp.topMargin=px(.023);
        panel.addView(b,lp);b.setOnClickListener(v->f.run());return b;
    }
    private void page(String label,String headline,String note){
        panel.removeAllViews();scroll.scrollTo(0,0);
        text(label,.048,MINT).setLetterSpacing(.08f);
        title=text(headline,.085,WHITE);detail=text(note,.053,GRAY);
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        width=getResources().getDisplayMetrics().widthPixels;
        scroll=new ScrollView(this);scroll.setBackgroundColor(0xff061214);
        panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(.145),px(.125),px(.145),px(.18));scroll.addView(panel);setContentView(scroll);
        page("WORKOUT PULSE","Oxygen","Checking watch sensors…");
    }
    @Override public void onResume(){
        super.onResume();resumed=true;
        if(service==null)connect();
        if(saved!=null)showSaved();
        else if(problem!=null)error(problem);
        else if(connected && !reading && !saving && waiting.isEmpty())home();
    }
    void connect(){
        int key=++run;
        try{
            service=new HealthTrackingService(new ConnectionListener(){
                public void onConnectionSuccess(){ui.post(()->{
                    if(key!=run||!resumed)return;
                    try{
                        supported.clear();supported.addAll(service.getTrackingCapability().getSupportHealthTrackerTypes());
                        connected=true;
                        if(saved==null && !saving && problem==null){
                            if(!waiting.isEmpty()){String w=waiting;waiting="";begin(w);}else home();
                        }
                    }catch(RuntimeException e){error("Sensor list unavailable");}
                });}
                public void onConnectionFailed(HealthTrackerException e){ui.post(()->lost(key));}
                public void onConnectionEnded(){ui.post(()->lost(key));}
            },this);
            service.connectService();
            ui.postDelayed(()->{if(key==run&&!connected&&saved==null&&!saving)lost(key);},9000);
        }catch(RuntimeException | LinkageError e){error("Check Health Sensor Service");}
    }
    void lost(int k){
        if(k!=run)return;
        connected=false;
        if(resumed && saved==null && !saving)error("Check Health Sensor Service");
    }
    void home(){
        if(!resumed)return;
        problem=null;saved=null;
        boolean ok=supported.contains(SPO2_ON_DEMAND);
        page("DIRECT  ·  WATCH","Blood oxygen",ok?"Wear snugly. Rest your arm and stay still up to 30 s.":"SpO₂ unavailable");
        if(ok)button("Measure",true,()->ask("oxygen"));
        button("More sensors",false,this::more);
        if(supported.contains(HEART_RATE_CONTINUOUS)){
            var prefs=getSharedPreferences("night",0);
            boolean on=prefs.getBoolean("ibi",false);
            button("Night beats · "+(on?"On":"Off"),false,()->{
                if(PulseService.active!=null||busy){error("Stop recording first");return;}
                prefs.edit().putBoolean("ibi",!on).apply();
                home();
            });
        }
        button("Night setup",false,()->startActivity(new Intent(this,NightSettings.class)));
        if(queued())queueButton();
        button("Samsung Health",false,()->{
            try{startActivity(new Intent("com.samsung.android.wear.shealth.intent.action.VIEW_SPO2_MAIN")
                .setPackage("com.samsung.android.wear.shealth"));}
            catch(RuntimeException e){error("Open Samsung Health on watch");}
        });
        text("Spot checks sync to your Mac. For wellness use only.",.049,GRAY);
        button("Done",false,this::finish);
    }
    void more(){
        page("OPTIONAL  ·  LAB","Raw signals","Foreground tests only. Raw samples go to your Mac.");
        if(supported.contains(HEART_RATE_CONTINUOUS))button("HR + beat intervals",true,()->ask("heart"));
        if(supported.contains(PPG_CONTINUOUS))button("Green, red + IR",false,()->ask("optical"));
        if(supported.contains(SKIN_TEMPERATURE_CONTINUOUS))button("Skin temperature",false,()->ask("skin"));
        if(supported.contains(ECG_ON_DEMAND))button("ECG waveform",false,()->ask("ecg"));
        text("One stream at a time. Raw optical readings cannot establish an oxygen percentage. No rhythm analysis.",.049,GRAY);
        button("Back",false,this::home);
    }
    boolean queued(){
        String[] q=getDir("outbox",0).list((f,n)->n.endsWith(".spot")||n.endsWith(".gz"));
        return q!=null && q.length>0;
    }
    private String permission(String m){
        if(Build.VERSION.SDK_INT<36)return "android.permission.BODY_SENSORS";
        return switch(m){
            case "oxygen" -> "android.permission.health.READ_OXYGEN_SATURATION";
            case "heart" -> "android.permission.health.READ_HEART_RATE";
            case "skin" -> "android.permission.health.READ_SKIN_TEMPERATURE";
            default -> "com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA";
        };
    }
    void ask(String m){
        if(PulseService.active!=null || busy){error("Finish the active session first");return;}
        if(getSystemService(BatteryManager.class).isCharging()){error("Remove from charger and wear the watch");return;}
        if(checkSelfPermission(permission(m))!=PackageManager.PERMISSION_GRANTED){
            waiting=m;requestPermissions(new String[]{permission(m)},17);
        }else begin(m);
    }
    @Override public void onRequestPermissionsResult(int req,String[] names,int[] grants){
        super.onRequestPermissionsResult(req,names,grants);
        if(req!=17)return;
        String m=waiting;
        if(m.isEmpty())return;
        if(grants.length==0 || grants[0]!=PackageManager.PERMISSION_GRANTED){waiting="";error("Access declined. No data saved.");return;}
        if(connected && resumed){waiting="";begin(m);}
    }
    void begin(String m){
        if(!resumed||!connected||PulseService.active!=null||busy||checkSelfPermission(permission(m))!=PackageManager.PERMISSION_GRANTED){
            error("Sensor unavailable · try again");return;
        }
        if(getSystemService(BatteryManager.class).isCharging()){error("Wear watch before measuring");return;}
        mode=m;problem=null;busy=reading=true;samples=0;lead=-1;lastLead=0;
        sensors=new JSONArray();records=new StringBuilder();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        HealthTrackerType kind=switch(m){
            case "oxygen" -> SPO2_ON_DEMAND;
            case "heart" -> HEART_RATE_CONTINUOUS;
            case "skin" -> SKIN_TEMPERATURE_CONTINUOUS;
            case "ecg" -> ECG_ON_DEMAND;
            default -> PPG_CONTINUOUS;
        };
        seconds=m.equals("ecg")?29:m.equals("oxygen")?30:60;
        page("DIRECT  ·  WATCH",m.equals("oxygen")?"Measuring…":"Recording",m.equals("ecg")?"Rest a finger on the Home button.":"Hold still");
        button("Cancel",false,()->{release();home();});
        try{
            HealthTracker tracker=kind==PPG_CONTINUOUS?service.getHealthTracker(kind,EnumSet.of(PpgType.GREEN,PpgType.RED,PpgType.IR)):service.getHealthTracker(kind);
            if(tracker==null){error("Sensor unavailable");return;}
            if(!m.equals("oxygen"))describe(m);
            int key=run;
            started=System.currentTimeMillis();elapsed=SystemClock.elapsedRealtime();
            attached.add(tracker);
            tracker.setEventListener(new HealthTracker.TrackerEventListener(){
                public void onDataReceived(List<DataPoint> points){
                    if(points==null)return;
                    List<DataPoint> copy=new ArrayList<>(points);
                    ui.post(()->{if(key==run&&reading&&tracker==current())accept(copy);});
                }
                public void onFlushCompleted(){}
                public void onError(HealthTracker.TrackerError reason){
                    ui.post(()->{if(key==run&&reading&&tracker==current())error(reason==HealthTracker.TrackerError.SDK_POLICY_ERROR?
                        "Check sensor developer mode":"Check sensor permission");});
                }
            });
            ui.post(clock);
        }catch(Exception e){error("Could not start sensor");}
    }
    private HealthTracker current(){return attached.isEmpty()?null:attached.get(0);}
    private final Runnable clock=new Runnable(){
        public void run(){
            if(!reading)return;
            long left=seconds*1000L-(SystemClock.elapsedRealtime()-elapsed);
            if(left<=0){
                if(mode.equals("oxygen"))error("Timed out · try again");
                else finishLab();
                return;
            }
            detail.setText((mode.equals("oxygen")?"Stay still":mode.equals("ecg")?(lead==0&&SystemClock.elapsedRealtime()-lastLead<1500?"Contact detected":"Touch Home lightly"):samples+" samples")+" · "+((left+999)/1000)+" s");
            ui.postDelayed(this,Math.min(500,left));
        }
    };
    private void describe(String m)throws Exception{
        String name=switch(m){
            case "heart" -> "BPM, interval count, [interval ms, status] pairs";
            case "skin" -> "Skin and ambient temperature (°C)";
            case "ecg" -> "ECG mV, sequence, lead off";
            default -> "Green, red, IR counts and respective status codes";
        };
        sensors.put(new JSONObject().put("type","samsung.sdk."+m).put("name",name)
            .put("id",91000+List.of("heart","skin","ecg","optical").indexOf(m)).put("registered",true));
    }
    private void accept(List<DataPoint> points){
        try{
            for(DataPoint p:points){
                long t=p.getTimestamp();
                if(mode.equals("oxygen")){
                    Integer s=p.getValue(ValueKey.SpO2Set.STATUS);
                    if(s==null||s==0)continue;
                    if(s!=2){error(Spot.failure(s));return;}
                    Integer pct=p.getValue(ValueKey.SpO2Set.SPO2);
                    if(!Spot.valid(s,pct,t,started,System.currentTimeMillis())){error("Invalid or stale reading");return;}
                    release();result=pct+"%";
                    store(()->DirectStore.spot(this,t,pct));return;
                }
                if(t<started || t>System.currentTimeMillis()+1000)continue;
                long ns=(t-started)*1000000L;
                switch(mode){
                    case "heart" -> {
                        List<Integer> beats=p.getValue(ValueKey.HeartRateSet.IBI_LIST);
                        List<Integer> flags=p.getValue(ValueKey.HeartRateSet.IBI_STATUS_LIST);
                        int n=beats==null?0:beats.size();
                        if(n>0&&(flags==null||flags.size()!=n))continue;
                        row(ns,p.getValue(ValueKey.HeartRateSet.HEART_RATE_STATUS),p.getValue(ValueKey.HeartRateSet.HEART_RATE),n);
                        for(int i=0;i<n;i++)records.append(' ').append(beats.get(i)).append(' ').append(flags.get(i));
                    }
                    case "skin" -> row(ns,p.getValue(ValueKey.SkinTemperatureSet.STATUS),p.getValue(ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE),p.getValue(ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE));
                    case "optical" -> row(ns,0,p.getValue(ValueKey.PpgSet.PPG_GREEN),p.getValue(ValueKey.PpgSet.PPG_RED),p.getValue(ValueKey.PpgSet.PPG_IR),p.getValue(ValueKey.PpgSet.GREEN_STATUS),p.getValue(ValueKey.PpgSet.RED_STATUS),p.getValue(ValueKey.PpgSet.IR_STATUS));
                    case "ecg" -> {
                        int flag=p.getValue(ValueKey.EcgSet.LEAD_OFF);
                        if(flag>=0){lead=flag;lastLead=SystemClock.elapsedRealtime();}
                        row(ns,0,p.getValue(ValueKey.EcgSet.ECG_MV),p.getValue(ValueKey.EcgSet.SEQUENCE),flag);
                    }
                }
                records.append('\n');samples++;
                if(records.length()>800000){finishLab();return;}
            }
        }catch(RuntimeException e){error("Incomplete sensor result");}
    }
    private void row(long t,int q,Number... values){
        records.append(t).append(" 0 ").append(q);
        for(Number v:values){
            if(v==null||!Double.isFinite(v.doubleValue()))throw new IllegalArgumentException();
            records.append(' ').append(v);
        }
    }
    void finishLab(){
        release();
        if(samples==0){error("No samples · retry");return;}
        long epoch=started;
        String body=records.toString()+(SystemClock.elapsedRealtime()-elapsed)*1000000L+" -2 0 1\n";
        JSONArray meta=sensors;
        result=samples+" samples";
        store(()->DirectStore.lab(this,epoch,meta,body));
    }
    void store(Callable<File> write){
        saving=true;page("DIRECT  ·  WATCH",result,"Saving on watch…");
        disk.execute(()->{
            try{
                File file=write.call();
                ui.post(()->{saving=false;saved=file;if(resumed){sync();showSaved();}});
            }catch(Exception e){ui.post(()->{saving=false;error("Storage failed · retry");});}
        });
    }
    void queueButton(){
        Button b=button("Sync saved data",false,this::sync);
        ui.post(new Runnable(){
            public void run(){
                if(!resumed||b.getParent()!=panel)return;
                if(!queued()){b.setText("Saved on Mac");b.setEnabled(false);return;}
                PulseService session=PulseService.active;
                boolean starting=SystemClock.elapsedRealtime()<startingSync;
                b.setEnabled(session==null&&!starting);
                b.setText(session!=null?"Sync in progress":starting?"Starting…":"Sync saved data");
                ui.postDelayed(this,650);
            }
        });
    }
    void sync(){
        if(PulseService.active==null && queued()){
            try{
                startingSync=SystemClock.elapsedRealtime()+1800;
                startForegroundService(new Intent(this,PulseService.class).setAction("SYNC_ONLY"));
                if(saved!=null&&resumed){ui.removeCallbacks(check);ui.post(check);}

            }
            catch(RuntimeException ignored){}
        }
    }
    void showSaved(){
        page("DIRECT  ·  WATCH",result,"Saved on watch");
        button("Done",true,this::finish);
        retryButton=button("Retry sync",false,this::sync);
        ui.removeCallbacks(check);ui.post(check);
    }
    final Runnable check=new Runnable(){
        public void run(){
            if(!resumed||saved==null)return;
            if(!saved.exists()){detail.setText("Saved on Mac");retryButton.setVisibility(View.GONE);return;}
            PulseService session=PulseService.active;
            boolean starting=SystemClock.elapsedRealtime()<startingSync;
            retryButton.setEnabled(session==null&&!starting);
            retryButton.setText(session!=null||starting?"Sync in progress":"Retry sync");
            detail.setText(session!=null?(session.syncOnly?session.syncState():"Waiting for session"):
                starting?"Starting sync…":"On watch · Mac unconfirmed");
            ui.postDelayed(this,800);
        }
    };
    void release(){
        ui.removeCallbacks(clock);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        reading=false;busy=false;
        for(HealthTracker h:attached)try{h.unsetEventListener();}catch(RuntimeException ignored){}
        attached.clear();
    }
    void error(String reason){
        release();problem=reason;
        if(!resumed)return;
        page("DIRECT  ·  WATCH","Check sensor",reason);
        button("Back",true,()->{if(connected)home();else finish();});
        if(queued())queueButton();
    }
    @Override public void onPause(){
        resumed=false;run++;connected=false;
        if(reading)problem="Measurement interrupted";
        release();ui.removeCallbacks(check);
        if(service!=null)try{service.disconnectService();}catch(RuntimeException ignored){}
        service=null;
        super.onPause();
    }
}
