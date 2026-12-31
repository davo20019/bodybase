package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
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
    private Look.Menu menu;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private static final ExecutorService disk=Executors.newSingleThreadExecutor();
    private final List<HealthTracker> attached=new ArrayList<>();
    private final Set<HealthTrackerType> supported=new HashSet<>();
    private HealthTrackingService service;
    private TextView detail;
    private TextView measurement,timer;
    private int run,seconds;
    private boolean resumed,connected,reading,saving;
    private String mode="",waiting="";
    private long started,elapsed,captureStart;
    private JSONArray sensors;
    private StringBuilder records;
    private File saved;
    private String result,problem;
    private int samples,lead=-1;
    private long lastLead,startingSync;
    private EcgContact contact;
    private String cuffId;
    private boolean test,autoArm;
    private boolean currentPrompt(){
        if(cuffId==null)return true;
        var prefs=getSharedPreferences("mac",0);
        return Look.toPhone(this)&&prefs.getLong("savedEcgRequest",0)!=getIntent().getLongExtra("issued",0)
            &&EcgContact.validRequest(cuffId,getIntent().getLongExtra("issued",0),
            prefs.getLong("lastEcgRequest",0),System.currentTimeMillis());
    }
    private Button retryButton;
    private Button button(String s,boolean primary,Runnable f){
        return menu.button(s,primary,f);
    }
    private void page(String headline,String note){
        menu.clear();menu.fixed();
        menu.title(headline);
        menu.body(note);
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        cuffId=getIntent().getStringExtra("cuffId");
        test=cuffId!=null&&getIntent().getBooleanExtra("test",false);
        autoArm=getIntent().getBooleanExtra("ecg",false)&&state==null;
        if(cuffId!=null){
            setTurnScreenOn(true);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        menu=new Look.Menu(this);setContentView(menu.scroll);
        page(getIntent().getBooleanExtra("ecg",false)?"ECG":
            getIntent().getBooleanExtra("advanced",false)?"Sensor checks":"Oxygen","Checking sensors…");
    }
    @Override public void onResume(){
        super.onResume();resumed=true;
        if(service==null&&!reading)connect();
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
        if(getIntent().getBooleanExtra("ecg",false)){
            if(!currentPrompt()){
                page("Prompt expired","A new ECG is separate from the cuff reading.");
                menu.pair("New ECG",()->{
                    startActivity(new Intent(this,DirectActivity.class).putExtra("ecg",true));
                    finish();
                },"Done",this::finish);
                return;
            }
            if(autoArm&&supported.contains(ECG_ON_DEMAND)){
                autoArm=false;
                ask("ecg");
                return;
            }
            page(test?"Contact test":"ECG",test?"No recording":"Support your arm");
            boolean ecg=supported.contains(ECG_ON_DEMAND);
            if(!ecg)menu.body("ECG unavailable. Check Samsung Health Sensor Service.");
            menu.body("For review only. No diagnosis or emergency alerts.");
            menu.pair(test?"Try test":"Try ECG",()->ask("ecg"),"Done",this::finish).setEnabled(ecg);
            if(queued())queueButton();
            return;
        }
        if(getIntent().getBooleanExtra("advanced",false)){more();return;}
        boolean ok=supported.contains(SPO2_ON_DEMAND);
        page("Blood oxygen",ok?"Up to 30 seconds":"Spot measurements unavailable");
        if(ok)menu.single("Measure",true,()->ask("oxygen"));
        else menu.single("Done",true,this::finish);
        menu.body("Sync to "+Look.target(this)+"\nFor wellness only");
    }
    void more(){
        menu.clear();menu.fixed();
        menu.title("Raw signals");
        menu.body("Sync to "+Look.target(this));
        menu.grid(sensor("HR",HEART_RATE_CONTINUOUS,"heart","HR + beat intervals"),
            sensor("Optical",PPG_CONTINUOUS,"optical","Green, red + IR. Raw readings cannot establish oxygen percentage."),
            sensor("Skin",SKIN_TEMPERATURE_CONTINUOUS,"skin","Skin temperature"),
            sensor("ECG",ECG_ON_DEMAND,"ecg","ECG waveform. For review only. No diagnosis or emergency alerts."));
    }
    private Button sensor(String label,HealthTrackerType type,String stream,String note){
        var key=menu.key(label,false,()->{
            page(label,note);
            menu.body("Keep open · No rhythm analysis");
            menu.pair("Start",()->ask(stream),"Back",this::more);
            if(stream.equals("heart"))menu.single("Day beats",false,this::beats);
        });
        key.setEnabled(supported.contains(type));
        return key;
    }
    private void beats(){
        var prefs=getSharedPreferences("night",0);
        boolean day=prefs.getBoolean("day_ibi",false);
        page("Day beats","Adds beat intervals to Record day only. Uses extra battery. All-day pulse stays unchanged.");
        menu.pair(day?"Turn off":"Turn on",()->{
            prefs.edit().putBoolean("day_ibi",!day).apply();
            more();
        },"Back",this::more);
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
        mode=m;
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
        if(m.equals("ecg")&&!currentPrompt()){home();return;}
        mode=m;problem=null;busy=reading=true;samples=0;lead=-1;lastLead=0;
        if(m.equals("ecg")){
            contact=new EcgContact();
            DayPulseService.ecgActive(true);
            if(cuffId!=null)getSystemService(NotificationManager.class).cancel(RemoteEcg.NOTICE);
        }
        sensors=new JSONArray();records=new StringBuilder();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        HealthTrackerType kind=switch(m){
            case "oxygen" -> SPO2_ON_DEMAND;
            case "heart" -> HEART_RATE_CONTINUOUS;
            case "skin" -> SKIN_TEMPERATURE_CONTINUOUS;
            case "ecg" -> ECG_ON_DEMAND;
            default -> PPG_CONTINUOUS;
        };
        seconds=m.equals("ecg")?(int)(EcgContact.WINDOW/1000):m.equals("oxygen")?30:60;
        menu.clear();menu.fixed();
        if(m.equals("ecg")){
            menu.title(test?"Contact test":cuffId!=null?"Cuff flag · ECG?":"ECG");
            var watch=new android.widget.ImageView(this);
            watch.setImageResource(R.drawable.home_key);
            watch.setContentDescription("Home · upper side key");
            menu.list.addView(watch,new LinearLayout.LayoutParams(-1,Look.dp(this,36)));
            measurement=menu.cap(test?"Touch Home · No recording":"Touch Home",Look.ACCENT);
        }else{
            menu.title(m.equals("oxygen")?"Blood oxygen":"Raw signals");
            timer=menu.line(seconds+" s",Look.GLASS,34);
            measurement=menu.body("Hold still");
        }
        menu.progress(1);
        button("Cancel",false,()->{release();if(m.equals("ecg"))finish();else home();});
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
                        "Samsung sensor access blocked":"Check sensor permission");});
                }
            });
            ui.post(clock);
        }catch(Exception e){error("Could not start sensor");}
    }
    private HealthTracker current(){return attached.isEmpty()?null:attached.get(0);}
    private final Runnable clock=new Runnable(){
        public void run(){
            if(!reading)return;
            long age=SystemClock.elapsedRealtime()-elapsed;
            if(mode.equals("ecg")&&!contact.started()){
                if(age>=EcgContact.WAIT){
                    error("No finger contact. Nothing saved.");return;
                }
                menu.progress(1f-(float)age/EcgContact.WAIT);
                ui.postDelayed(this,250);
                return;
            }
            long left=seconds*1000L-age;
            if(left<=0){
                if(mode.equals("oxygen"))error("Timed out · try again");
                else finishLab();
                return;
            }
            String status=switch(mode){
                case "oxygen" -> "Hold still";
                case "ecg" -> {
                    boolean good=lead==0&&SystemClock.elapsedRealtime()-lastLead<1500;
                    measurement.setTextColor(good?Look.SOFT:Look.WARN);
                    yield good?"Contact":"Touch Home";
                }
                default -> samples+" samples";
            };
            long window=mode.equals("ecg")?EcgContact.WINDOW-captureStart:seconds*1000L;
            timer.setText(((left+999)/1000)+" s");
            measurement.setText(status);
            menu.progress((float)left/window);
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
                if(mode.equals("ecg")){
                    int flag=p.getValue(ValueKey.EcgSet.LEAD_OFF);
                    if(contact.accept(t,flag)){
                        if(SystemClock.elapsedRealtime()-elapsed>=EcgContact.WAIT){
                            error("Contact timed out. Nothing saved.");return;
                        }
                        if(test){
                            release();
                            page("Test complete","Finger contact detected. No recording saved.");
                            button("Done",true,this::finish);
                            return;
                        }
                        // Keep only whole packets from confirmed contact onwards. The
                        // on-demand tracker deadline still runs from sensor activation.
                        started=t;
                        captureStart=SystemClock.elapsedRealtime()-elapsed;
                        menu.clear();menu.fixed();
                        menu.title("ECG waveform");
                        timer=menu.line("● REC",Look.GLASS,32);
                        measurement=menu.body("Contact");
                        ui.removeCallbacks(clock);
                        ui.post(clock);
                        button("Cancel",false,()->{release();finish();});
                    }
                    if(!contact.started())continue;
                }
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
        if(mode.equals("ecg")&&(test||!contact.enough())){
            error("Too little contact. Nothing saved.");return;
        }
        if(samples==0){error("No samples · retry");return;}
        long epoch=started;
        long duration=mode.equals("ecg")?Math.max(0,System.currentTimeMillis()-epoch):SystemClock.elapsedRealtime()-elapsed;
        String body=records.toString()+duration*1000000L+" -2 0 1\n";
        JSONArray meta=sensors;
        result=mode.equals("ecg")?(cuffId==null?"ECG waveform":"Cuff ECG"):samples+" samples";
        store(()->DirectStore.lab(this,epoch,meta,body,cuffId));
    }
    void store(Callable<File> write){
        saving=true;
        resultCard("Saving on watch…");
        disk.execute(()->{
            try{
                File file=write.call();
                ui.post(()->{
                    saving=false;saved=file;
                    if(cuffId!=null)getSharedPreferences("mac",0).edit()
                        .putLong("savedEcgRequest",getIntent().getLongExtra("issued",0)).apply();
                    if(resumed){Look.complete(menu.scroll);sync();showSaved();}
                });
            }catch(Exception e){ui.post(()->{saving=false;error("Storage failed · retry");});}
        });
    }
    void queueButton(){
        Button b=button("Sync saved data",false,this::sync);
        ui.post(new Runnable(){
            public void run(){
                if(!resumed||!b.isAttachedToWindow())return;
                if(!queued()){b.setText(Look.saved(DirectActivity.this));b.setEnabled(false);return;}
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
    private void resultCard(String status){
        menu.clear();menu.fixed();
        boolean oxygen=mode.equals("oxygen");
        menu.title(oxygen?"Blood oxygen":"Sensor result");
        if(oxygen){
            var percent=menu.title(result);
            percent.setTextSize(36);
            percent.setTextColor(Look.GLASS);
            detail=menu.body(status);
            menu.body("For wellness only");
        }else{
            menu.cap(result,Look.GLASS);
            detail=menu.body(status);
            if(mode.equals("ecg"))menu.body("For review only. No diagnosis or emergency alerts.");
        }
    }
    void showSaved(){
        resultCard("✓ Saved on watch");
        retryButton=menu.pair("Retry",()->{
            if(saved!=null&&saved.exists())sync();else home();
        },"Done",this::finish);
        retryButton.setContentDescription("Retry sync");
        ui.removeCallbacks(check);ui.post(check);
    }
    final Runnable check=new Runnable(){
        public void run(){
            if(!resumed||saved==null)return;
            if(!saved.exists()){
                detail.setText("✓ "+Look.saved(DirectActivity.this));
                retryButton.setEnabled(true);
                retryButton.setText("Retry");
                retryButton.setContentDescription("Return to measurement");
                return;
            }
            PulseService session=PulseService.active;
            boolean starting=SystemClock.elapsedRealtime()<startingSync;
            retryButton.setEnabled(session==null&&!starting);
            retryButton.setText(session!=null||starting?"Syncing":"Retry");
            retryButton.setContentDescription(session!=null||starting?"Sync in progress":"Retry sync");
            String sync=session!=null?(session.syncOnly?"Syncing":"Waiting for session"):
                starting?"Syncing":"Sync pending";
            detail.setText("Saved · "+sync);
            ui.postDelayed(this,800);
        }
    };
    void release(){
        ui.removeCallbacks(clock);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean resumePulse=reading&&mode.equals("ecg");
        if(reading)busy=false;
        reading=false;
        for(HealthTracker h:attached)try{h.unsetEventListener();}catch(RuntimeException ignored){}
        attached.clear();
        if(resumePulse)DayPulseService.ecgActive(false);
    }
    void error(String reason){
        release();problem=reason;
        if(!resumed)return;
        Look.error(menu.scroll);
        page("Check sensor",reason);
        if(mode.equals("ecg")&&!currentPrompt()){home();return;}
        menu.pair("Retry",()->{
            if(connected&&!mode.isEmpty())ask(mode);
            else recreate();
        },"Done",this::finish);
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
