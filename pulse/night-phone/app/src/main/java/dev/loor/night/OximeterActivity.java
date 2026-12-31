package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.SharedPreferences;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.time.*;
import java.time.format.*;
import java.util.*;
import org.json.*;
import static dev.loor.night.NightUi.*;

/** Manual sessions stop with the screen. Automatic sync belongs to RingService. */
@SuppressLint("MissingPermission")
public final class OximeterActivity extends Activity {
    private record Entry(String date,String detail,double coverage){}
    /** One hour of the day. The entry is null when nothing was recorded. */
    private record Hour(String name,String average,Entry entry){}
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Set<String> seen=new HashSet<>();
    private NightUi ui;
    private LinearLayout body,choices,history,dock,livePage,dayPage;
    private ImageView more;
    private int tab,chosenHour=-1;
    private java.util.function.IntConsumer tabs;
    private TextView status,statusBadge,sync,live,cancel,automatic;
    private TextView stored;
    private LinearLayout hourly;
    private LocalDate day;
    private TextView pickDay;
    private int dayRequest;
    private long lastRefresh=-1;
    private boolean busy,wasAuto;
    private int shownRevision;
    private SharedPreferences prefs;
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private Thread worker;
    private boolean preview;
    private LiveOximeter window;
    private int generation;
    private final Runnable timeout=()->{
        stopScan();
        if(seen.isEmpty())finishTask("No oximeter found. Wake it and try again.");
        else status.setText("Choose your oximeter");
    };

    private TextView button(String title,boolean primary,Runnable action){
        var b=ui.button(title,primary);
        body.addView(b,ui.full(12));
        b.setOnClickListener(v->action.run());
        return b;
    }
    private LinearLayout readout;
    private dev.loor.brand.Digits oxygenNow,pulseNow;
    private dev.loor.brand.Digits big(LinearLayout line,String label){
        var box=ui.stack(false);
        var digits=ui.digits(64,SEGMENT);box.addView(digits,ui.size(-2,-2));
        box.addView(ui.text(label,SMALL+1,GLASS_INK,true),ui.full(8));
        line.addView(box,line.getOrientation()==LinearLayout.HORIZONTAL?new LinearLayout.LayoutParams(0,-2,1):
            ui.full(line.getChildCount()==0?0:16));
        return digits;
    }
    /** Large enough to read at arm's length. Hidden when there is nothing to show. */
    private void readout(PulseOximeter.Reading v){
        boolean on=v!=null&&(v.oxygen()>0||v.pulse()>0);
        readout.setVisibility(on?View.VISIBLE:View.GONE);
        if(!on)return;
        String oxygen=v.oxygen()>0?Long.toString(Math.round(v.oxygen())):"--",pulse=v.pulse()>0?Long.toString(Math.round(v.pulse())):"--";
        oxygenNow.set(oxygen);pulseNow.set(pulse);
        readout.setContentDescription("Oxygen "+oxygen+" percent. Pulse "+pulse+" beats per minute.");
        ui.set(status,v.battery()<0?"Connected":"Connected · Battery "+v.battery()+"%");
    }
    /** How much of the time has readings, as a bar. */
    private void coverage(LinearLayout group,Entry e,View.OnClickListener click){
        if(group.getChildCount()>0)ui.divider(group,16);
        var box=ui.stack(false);ui.pad(box,16,14);box.setMinimumHeight(ui.dp(62));
        box.addView(ui.text(e.date(),BODY,INK,true),ui.full(0));
        box.addView(ui.text(e.detail(),SMALL,SOFT,false),ui.full(4));
        var track=bar(e.coverage());
        track.setContentDescription(Math.round(100*Math.max(0,Math.min(1,e.coverage())))+"% covered");
        var lp=ui.size(-1,ui.dp(6));lp.topMargin=ui.dp(10);box.addView(track,lp);
        if(click!=null){ui.ripple(box,0,8);ui.asButton(box);box.setOnClickListener(click);}
        group.addView(box,ui.full(0));
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(PhoneHost.redirect(this))return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prefs=RingService.prefs(this);
        ui=new NightUi(this);
        var root=ui.stack(false);ui.insets(root);
        more=ui.overflow("Pulse oximeter",menu->menu.add("Forget device","Saved recordings stay.",this::forget));
        ui.topBar(root,"Pulse oximeter",ui.beside(ui.info("oximeters","Experimental. Connecting an O2Ring S sets its clock to this phone’s time.\n\nTo sync recordings, take the ring off and wait for its countdown."
            +(PhoneHost.LOCAL?"\n\nAssistants see live readings only if you allow Live oximeter under Sharing.":"")),more),null);
        var scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        body=ui.stack(false);scroll.addView(body);ui.pad(body,20,10);
        var page=body;
        if(PhoneHost.LOCAL){
            tab=state==null?0:state.getInt("tab");
            tabs=ui.tabs(page,0,new String[]{"Live","By hour","Recordings"},tab,i->{tab=i;show();scroll.scrollTo(0,0);});
        }
        livePage=ui.stack(false);page.addView(livePage,ui.full(0));body=livePage;
        var card=ui.group(body,10);ui.pad(card,16,14);
        var head=ui.stack(true);
        status=ui.text("",BODY+1,INK,true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        head.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        statusBadge=ui.badge("",SOFT);
        var blp=ui.size(-2,-2);blp.leftMargin=ui.dp(8);
        head.addView(statusBadge,blp);
        card.addView(head,ui.full(0));
        readout=ui.glass(card,12);ui.pad(readout,16,14);readout.setVisibility(View.GONE);
        var line=ui.actionLine(readout,0,300);
        oxygenNow=big(line,"Oxygen · %");pulseNow=big(line,"Pulse · bpm");
        if(PhoneHost.LOCAL)stored=ui.note(card,"",6);
        choices=ui.group(body,14);choices.setVisibility(View.GONE);
        live=button("View live readings",true,()->begin(true));
        sync=button("Sync recordings",false,()->begin(false));
        automatic=button("Turn on automatic sync",false,this::toggleAuto);
        if(PhoneHost.LOCAL){
            dayPage=ui.stack(false);page.addView(dayPage,ui.full(0));body=dayPage;
            pickDay=button("Today",false,this::chooseDay);
            hourly=ui.stack(false);dayPage.addView(hourly,ui.full(0));
        }
        history=ui.stack(false);page.addView(history,ui.full(0));
        // Stopping stays in reach from every tab.
        dock=ui.stack(false);root.addView(dock,ui.full(0));
        cancel=ui.stopButton("Disconnect",true);
        cancel.setOnClickListener(v->finishTask("Disconnected"));
        ui.footerDock(dock).addView(cancel,ui.full(0));
        show();
        setContentView(root);
        finishTask(prefs.contains("address")?prefs.getString("profile","Oximeter"):"No oximeter connected");
    }

    private void show(){
        livePage.setVisibility(tab==0?View.VISIBLE:View.GONE);
        if(dayPage!=null)dayPage.setVisibility(tab==1?View.VISIBLE:View.GONE);
        history.setVisibility(tab==2?View.VISIBLE:View.GONE);
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("tab",tab);super.onSaveInstanceState(out);}
    private void forget(){
        if(busy)return;
        // The confirmation is on the first tab.
        if(tabs!=null){tab=0;tabs.accept(0);show();}
        RingService.disable(this);
        prefs.edit().clear().apply();
        refreshAuto();
        finishTask("Device forgotten. Saved recordings are unchanged.");
    }
    private void toggleAuto(){
        if(RingService.enabled(this)){
            RingService.disable(this);
            refreshAuto();
            return;
        }
        new android.app.AlertDialog.Builder(this).setTitle("Turn on automatic sync?")
            .setMessage("Stays connected to your ring with the screen off and uses extra battery. Assistants with Live oximeter permission can read current values.")
            .setNegativeButton("Cancel",null).setPositiveButton("Turn on",(d,w)->{
                if(!MeterService.allowed(this)){
                    status.setText("Allow Nearby devices in app settings first.");return;
                }
                prefs.edit().putBoolean("autoSync",true).apply();
                if(!RingService.restore(this)){
                    RingService.disable(this);
                    status.setText("Couldn’t start automatic sync. Check Bluetooth and try again.");
                }
                refreshAuto();
            }).show();
    }
    private final Runnable poll=this::refreshAuto;
    private void refreshAuto(){
        main.removeCallbacks(poll);
        boolean on=RingService.enabled(this);
        if(on!=wasAuto){
            wasAuto=on;
            if(!busy)busy(false);
            if(!on){readout(null);status.setText("Automatic sync off");}
        }
        if(on){
            var value=RingService.reading();
            readout(value);
            if(readout.getVisibility()!=View.VISIBLE)ui.set(status,RingService.display());
            if(shownRevision!=RingService.revision){
                shownRevision=RingService.revision;
                loadHistory();
                loadDay();
            }
        }
        if(PhoneHost.LOCAL){
            long saved=RingService.lastSaved;
            ui.set(stored,RingService.saveFailed?"Couldn’t save a reading. Check available storage.":
                saved==0?"":"Last saved · "+Latest.when(this,saved));
            stored.setVisibility(stored.length()==0?View.GONE:View.VISIBLE);
            if(day==null&&saved>0&&saved!=lastRefresh&&(lastRefresh==0||Math.abs(saved-lastRefresh)>=30000))
                loadDay();
            main.postDelayed(poll,1000);
        }
    }
    @Override protected void onStart(){
        super.onStart();
        if(status==null)return;
        RingService.restore(this);
        shownRevision=RingService.revision;
        if(PhoneHost.LOCAL)loadDay();
        refreshAuto();
        loadHistory();
    }

    private void chooseDay(){
        LocalDate current=day==null?LocalDate.now():day;
        var picker=new android.app.DatePickerDialog(this,(dialog,y,m,d)->{
            LocalDate chosen=LocalDate.of(y,m+1,d);
            day=chosen.equals(LocalDate.now())?null:chosen;chosenHour=-1;
            loadDay();
        },current.getYear(),current.getMonthValue()-1,current.getDayOfMonth());
        picker.getDatePicker().setMaxDate(System.currentTimeMillis());
        picker.show();
    }
    private void loadDay(){
        int token=++dayRequest;
        lastRefresh=RingService.lastSaved;
        ZoneId zone=ZoneId.systemDefault();
        LocalDate date=day==null?LocalDate.now(zone):day;
        long start=date.atStartOfDay(zone).toInstant().toEpochMilli();
        long end=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        new Thread(()->{
            // A day has 23 or 25 hours when the clocks change.
            var slots=new Hour[(int)((end-start)/3600000)];
            var brief=DateTimeFormatter.ofPattern(android.text.format.DateFormat.is24HourFormat(this)?"HH":"h a",Locale.getDefault()).withZone(zone);
            for(int i=0;i<slots.length;i++)slots[i]=new Hour(brief.format(Instant.ofEpochMilli(start+i*3600000L)),"",null);
            String warning=null;
            try{
                var data=new JSONObject(PhoneHost.call(this,"ring_day",Long.toString(start),Long.toString(end)));
                var hours=data.getJSONArray("hours");
                var clock=DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone);
                for(int i=0;i<hours.length();i++){
                    var row=hours.getJSONObject(i);
                    String range=clock.format(Instant.ofEpochMilli(row.getLong("first")))+" – "+
                        clock.format(Instant.ofEpochMilli(row.getLong("last")));
                    // Seconds saved live, plus those the ring's own file filled in afterwards.
                    int covered=row.getInt("phone_seconds")+row.getInt("recovered_seconds");
                    int slot=(int)((row.getLong("hour")-start)/3600000);
                    if(slot<0||slot>=slots.length)continue;
                    slots[slot]=new Hour(slots[slot].name(),row.isNull("average")?"—":Math.round(row.getDouble("average"))+"%",
                        new Entry(range,metrics(row),covered/3600.0));
                }
                if(data.getInt("damaged")>0)warning="Some readings couldn’t be opened or timed reliably.";
                if(data.getInt("conflicts")>0)warning=(warning==null?"":warning+" ")+"Conflicting ring values were skipped.";
            }catch(Exception unavailable){warning="Couldn’t open this day. Choose the date again.";}
            String error=warning;
            main.post(()->{
                if(token!=dayRequest||isDestroyed()||isFinishing())return;
                hourly.removeAllViews();
                ui.set(pickDay,day==null?"Today":date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)));
                if(error!=null)ui.note(hourly,error,8);
                if(java.util.Arrays.stream(slots).allMatch(h->h.entry()==null)){
                    if(error==null)ui.note(hourly,"No readings this day",10);
                    return;
                }
                if(ui.roomy())grid(slots);
                else{
                    var group=ui.group(hourly,10);
                    for(var h:slots)if(h.entry()!=null)coverage(group,h.entry(),null);
                }
            });
        },"ring-day").start();
    }
    /** The day at a glance, four hours to a line. Tapping one shows the rest of it underneath. */
    private void grid(Hour[] slots){
        if(chosenHour<0||chosenHour>=slots.length||slots[chosenHour].entry()==null)
            for(int i=0;i<slots.length;i++)if(slots[i].entry()!=null)chosenHour=i;
        var cells=new LinearLayout[slots.length];
        var lines=ui.stack(false);hourly.addView(lines,ui.full(10));
        var detail=ui.stack(false);hourly.addView(detail,ui.full(0));
        Runnable select=()->{
            for(int i=0;i<cells.length;i++){
                boolean on=i==chosenHour;
                cells[i].setSelected(on);
                if(slots[i].entry()==null)cells[i].setBackground(ui.round(BG,12,LINE,Math.max(1,ui.dp(1))));
                else ui.rippleCard(cells[i],on?TINT:CARD,12,on?ACCENT:EDGE,Math.max(1,ui.dp(on?2:1)),ACCENT);
            }
            detail.removeAllViews();
            coverage(ui.group(detail,10),slots[chosenHour].entry(),null);
        };
        LinearLayout line=null;
        for(int i=0;i<slots.length;i++){
            if(i%4==0){line=ui.stack(true);lines.addView(line,ui.full(i==0?0:6));}
            var h=slots[i];var e=h.entry();int index=i;
            var cell=cells[i]=ui.stack(false);cell.setGravity(Gravity.CENTER);cell.setMinimumHeight(ui.dp(60));ui.pad(cell,8,6);
            var name=ui.text(h.name(),14,SOFT,false);name.setGravity(Gravity.CENTER);cell.addView(name,ui.full(0));
            if(e!=null){
                var average=ui.text(h.average(),BODY,INK,true);average.setGravity(Gravity.CENTER);cell.addView(average,ui.full(1));
                cell.addView(bar(e.coverage()),ui.size(-1,ui.dp(4)));
                ((LinearLayout.LayoutParams)cell.getChildAt(2).getLayoutParams()).topMargin=ui.dp(5);
                ui.asButton(cell);cell.setOnClickListener(v->{chosenHour=index;select.run();});
                cell.setContentDescription(e.date()+". "+e.detail()+". "+Math.round(100*Math.min(1,e.coverage()))+"% covered");
            }else{cell.setFocusable(true);cell.setContentDescription(h.name()+". No readings");}
            var lp=ui.size(0,-1);lp.weight=1;if(i%4>0)lp.leftMargin=ui.dp(6);line.addView(cell,lp);
        }
        for(int i=slots.length;i%4!=0;i++){var lp=ui.size(0,1);lp.weight=1;lp.leftMargin=ui.dp(6);line.addView(new View(this),lp);}
        select.run();
    }
    private View bar(double coverage){
        var track=new FrameLayout(this);track.setBackground(ui.round(LINE,3));track.setClipToOutline(true);
        var fill=new LinearLayout(this);
        float part=(float)Math.max(0,Math.min(1,coverage));
        var bar=new View(this);bar.setBackground(ui.round(INK,3));
        fill.addView(bar,new LinearLayout.LayoutParams(0,-1,part));
        fill.addView(new View(this),new LinearLayout.LayoutParams(0,-1,1-part));
        track.addView(fill,new FrameLayout.LayoutParams(-1,-1));
        return track;
    }
    private static String metrics(JSONObject row)throws JSONException{
        String oxygen=row.isNull("average")?"No usable oxygen":row.getString("average")+"% avg · "+row.getInt("lowest")+"% low";
        String pulse=row.isNull("pulse")?"No usable pulse":row.getInt("pulse")+" bpm avg";
        return oxygen+" · "+pulse;
    }

    private void loadHistory(){
        if(!PhoneHost.LOCAL)return;
        int current=++historyRequest;
        new Thread(()->{
            var entries=new ArrayList<Entry>();
            var ids=new ArrayList<String>();
            String err=null;
            try{
                var rows=new JSONArray(PhoneHost.call(this,"recent_ring"));
                var stamp=DateTimeFormatter.ofPattern("uuuuMMddHHmmss",Locale.ROOT);
                var label=DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM,FormatStyle.SHORT);
                for(int i=0;i<rows.length();i++){
                    var row=rows.getJSONObject(i);
                    String date=LocalDateTime.parse(row.getString("stamp"),stamp).format(label);
                    ids.add(row.getString("stamp"));
                    int seconds=row.getInt("seconds"),usable=row.getInt("usable");
                    entries.add(new Entry(date,metrics(row)+" · "+duration(seconds),seconds==0?0:usable/(double)seconds));
                }
            }catch(Exception unavailable){err="Couldn’t open saved recordings. Reopen this screen to retry.";}
            String failure=err;
            main.post(()->{
                if(current!=historyRequest||isDestroyed()||isFinishing())return;
                history.removeAllViews();
                if(failure!=null){ui.note(history,failure,8);return;}
                if(entries.isEmpty()){ui.note(history,"No recordings yet",8);return;}
                var group=ui.group(history,10);
                for(int i=0;i<entries.size();i++){
                    Entry e=entries.get(i);
                    String id=ids.get(i);
                    coverage(group,e,v->reviewRing(id,e.date(),0));
                }
            });
        },"ring-history").start();
    }
    private int historyRequest,reviewRequest;
    private void reviewRing(String id,String date,int offset){
        int request=++reviewRequest;
        var view=new ScrollView(this);
        var content=ui.stack(false);
        ui.pad(content,20,18);
        view.addView(content);
        var label=ui.note(content,"Checking the saved recording…",0);
        var dialog=new android.app.AlertDialog.Builder(this).setTitle("Oxygen dips · "+date)
            .setView(view).setNegativeButton("Close",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
        new Thread(()->{
            try{
                var page=new JSONObject(PhoneHost.call(this,"review_ring",id,Integer.toString(offset)));
                var text=page.getString("text");
                int next=page.optInt("next_offset",-1);
                main.post(()->{
                    if(request!=reviewRequest||!dialog.isShowing()||isDestroyed()||isFinishing())return;
                    label.setText(text);
                    if(next>=0){
                        var more=ui.button("Next dips",false);
                        content.addView(more,ui.full(12));
                        more.setOnClickListener(v->{dialog.dismiss();reviewRing(id,date,next);});
                    }
                });
            }catch(Exception unavailable){
                main.post(()->{if(dialog.isShowing())label.setText("Couldn’t read this recording. Reopen it to retry.");});
            }
        },"ring-review").start();
    }
    private static String duration(int seconds){
        if(seconds<60)return seconds+" sec";
        return (seconds>=3600?seconds/3600+" hr ":"")+seconds/60%60+" min";
    }
    private void busy(boolean active){
        busy=active;
        boolean auto=RingService.enabled(this);
        automatic.setVisibility(!active&&PhoneHost.LOCAL&&(auto||RingService.selected(this))?View.VISIBLE:View.GONE);
        automatic.setText(auto?"Turn off automatic sync":"Turn on automatic sync");
        sync.setVisibility(auto||active||PulseOximeter.STANDARD.label.equals(prefs.getString("profile",""))?View.GONE:View.VISIBLE);
        live.setVisibility(auto||active?View.GONE:View.VISIBLE);
        more.setVisibility(!active&&prefs.contains("address")?View.VISIBLE:View.GONE);
        dock.setVisibility(active?View.VISIBLE:View.GONE);
        if(auto)ui.styleBadge(statusBadge,"On",ACCENT);
        else if(active)ui.styleBadge(statusBadge,preview?"Live":"Syncing",ACCENT);
        else ui.styleBadge(statusBadge,"Off",SOFT);
        if(active)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void finishTask(String message){
        generation++;
        if(window!=null){window.disconnect();window=null;}
        stopScan();
        if(worker!=null){worker.interrupt();worker=null;}
        nearby.clear();choices.removeAllViews();choices.setVisibility(View.GONE);
        busy(false);readout(null);
        status.setText(message);
    }
    @Override protected void onStop(){
        dayRequest++;
        main.removeCallbacks(poll);
        if(busy)finishTask("Disconnected · Ready to reconnect");
        super.onStop();
    }
    private void stopScan(){
        main.removeCallbacks(timeout);
        if(scan!=null){
            try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
            scan=null;
        }
    }
    private void begin(boolean showLive){
        if(RingService.enabled(this))return;
        preview=showLive;
        if(!showLive&&!PhoneHost.LOCAL&&!HomeDevices.paired(this)){
            status.setText("Set up phone storage or pair a Mac before syncing. Live readings work without a Mac.");
            return;
        }
        if(!MeterService.allowed(this)){
            if(Listen.running){status.setText("Stop listening before granting Nearby devices access.");return;}
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},1);
            return;
        }
        try{
            var adapter=getSystemService(BluetoothManager.class).getAdapter();
            if(adapter==null||(scanner=adapter.getBluetoothLeScanner())==null){
                status.setText("Turn on Bluetooth, then try again.");return;
            }
            if(showLive&&PhoneHost.LOCAL)window=LiveOximeter.begin();
            busy(true);
            seen.clear();
            cancel.setText("Cancel");
            status.setText(showLive?"Looking for oximeters…":"Looking for O2Ring S…");
            scan=new ScanCallback(){
                @Override public void onScanResult(int type,ScanResult item){
                    if(this!=scan)return;
                    try{found(item);}catch(SecurityException denied){finishTask("Allow Nearby devices access to connect.");}
                }
                @Override public void onScanFailed(int error){
                    if(this==scan)finishTask("Bluetooth scan unavailable. Wait a moment and try again.");
                }
            };
            scanner.startScan(null,new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan);
            main.postDelayed(timeout,15000);
        }catch(RuntimeException unavailable){finishTask("Check Bluetooth and Nearby devices access, then try again.");}
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==1&&MeterService.allowed(this))begin(preview);
        else status.setText("Allow Nearby devices in BodyReadout’s app settings to connect.");
    }
    private record Nearby(ScanResult item,String address,String name,PulseOximeter profile){}
    private final ArrayList<Nearby> nearby=new ArrayList<>();
    private static String address(Nearby n){return n.address().substring(n.address().length()-5);}
    private void found(ScanResult item){
        var record=item.getScanRecord();
        if(record==null)return;
        var services=record.getServiceUuids();
        String name=record.getDeviceName();
        var profile=PulseOximeter.identify(name,services!=null&&DeviceProfile.resolve("plx",
            d->services.contains(new ParcelUuid(d.service())))!=null,
            services!=null&&services.contains(new ParcelUuid(O2Ring.SERVICE)),record.getManufacturerSpecificData(0xf34e)!=null);
        if(profile==null||(!preview&&!profile.recordings))return;
        BluetoothDevice device=item.getDevice();
        String address=device.getAddress(),saved=prefs.getString("address",null);
        if(saved!=null&&(!saved.equals(address)||!profile.label.equals(prefs.getString("profile",""))))return;
        if(!seen.add(address))return;
        if(saved!=null){connect(item,address,profile);return;}
        status.setText("Choose your oximeter");
        nearby.add(new Nearby(item,address,name==null?profile.label:name,profile));
        nearby.sort(Comparator.comparingInt((Nearby n)->n.item().getRssi()).reversed());
        choices.setVisibility(View.VISIBLE);choices.removeAllViews();
        for(int i=0;i<nearby.size();i++){
            var n=nearby.get(i);
            // Two rings of the same model need something to tell them apart.
            String suffix=address(n);
            ui.row(choices,R.drawable.ic_oxygen,ACCENT,n.name(),(i==0&&nearby.size()>1?"Nearest · ":"")+suffix,
                v->connect(n.item(),n.address(),n.profile()));
        }
    }
    private void connect(ScanResult item,String address,PulseOximeter profile){
        stopScan();
        nearby.clear();choices.removeAllViews();choices.setVisibility(View.GONE);
        cancel.setText("Disconnect");
        status.setText("Connecting to "+profile.label+"…");
        int task=++generation;
        boolean showLive=preview;
        var session=window;
        if(session!=null)OximeterLink.track(session,this,item.getDevice());
        worker=new Thread(()->{
            String result;
            try(var link=new OximeterLink();
                RingSession vendor=profile==PulseOximeter.WELLUE?RingDriver.create(getApplication(),item,showLive):null){
                if(vendor==null)link.open(getApplicationContext(),item.getDevice(),profile);
                RingSession ring=vendor==null?new O2Ring(link):vendor;
                if(profile==PulseOximeter.WELLUE)ring.start();
                main.post(()->{if(task==generation)prefs.edit().putString("address",address).putString("profile",profile.label).apply();});
                if(showLive){
                    if(session!=null)session.connected();
                    String waiting="Connected · Waiting for a reading";
                    update(task,waiting);
                    while(true){
                        boolean isRing=profile==PulseOximeter.WELLUE;
                        var sample=isRing?ring.sample():new RingSync.Sample(link.measurement(),RingSync.State.UNKNOWN);
                        if(session!=null)RingService.receive(this,session,sample,isRing,SystemClock.elapsedRealtime());
                        var value=sample.reading();
                        main.post(()->{
                            if(task!=generation)return;
                            readout(value);
                            if(readout.getVisibility()!=View.VISIBLE)ui.set(status,waiting);
                        });
                        if(profile==PulseOximeter.WELLUE&&vendor==null)Thread.sleep(1000);
                    }
                }
                result=download(task,ring);
            }catch(InterruptedException stopped){return;}
            catch(IOException error){result=error.getMessage();}
            catch(Exception error){result="Couldn’t connect. Check Bluetooth and try again.";}
            finally{if(session!=null)session.disconnect();}
            String message=result;
            main.post(()->{
                if(task!=generation)return;
                worker=null;
                finishTask(message);
                if(!showLive){
                    loadHistory();
                    if(PhoneHost.LOCAL)loadDay();
                }
            });
        },"oximeter-ble");
        worker.start();
    }
    private void update(int task,String text){
        main.post(()->{if(task==generation)ui.set(status,text);});
    }
    static String format(PulseOximeter.Reading v){
        var number=new java.text.DecimalFormat("0.#");
        String battery=v.battery()<0?"":"\nBattery · "+v.battery()+"%";
        String values=v.oxygen()==0&&v.pulse()==0?"Connected · Waiting for a reading":
            "Oxygen "+(v.oxygen()==0?"—":number.format(v.oxygen())+"%")+" · Pulse "+
            (v.pulse()==0?"—":number.format(v.pulse())+" bpm");
        return values+battery;
    }
    private String download(int task,RingSession ring)throws Exception{
        var result=RingSync.transfer(ring,text->update(task,text),(stamp,data)->{
            try{RingService.save(this,stamp,data);}
            catch(Exception unavailable){
                throw new IOException("Couldn’t save recording. "+(PhoneHost.LOCAL?
                    "Check storage and recording times.":"Check home Wi-Fi and update the Mac receiver.")+" Retry sync. Originals stay on the ring.");
            }
        });
        int saved=result.saved(),skipped=result.unfinished();
        if(saved+skipped==0)return "Connected · No recordings yet. Sync again after the countdown.";
        return saved+(saved==1?" recording":" recordings")+(PhoneHost.LOCAL?" synced on this phone":" synced to Mac")+
            (skipped==0?"":" · "+skipped+" unfinished or unsupported. Sync again after the countdown.");
    }
}
