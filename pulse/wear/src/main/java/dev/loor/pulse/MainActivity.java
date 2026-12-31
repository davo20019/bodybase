package dev.loor.pulse;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Locale;

public final class MainActivity extends Activity {
    static final int MINT=Look.GLASS, AMBER=Look.WARN, WHITE=Look.INK, MUTED=Look.SOFT;
    private final String[] permissions = {
        Build.VERSION.SDK_INT >= 36 ? "android.permission.health.READ_HEART_RATE" : Manifest.permission.BODY_SENSORS,
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT
    };
    private FrameLayout face;
    private TextView heading, value, metric, detail;
    private Dial dial;
    private Button action, cancel, cues;
    private boolean showingCues;
    private int metricIndex;
    private WorkoutScreen lastFrame;
    private long shownSeconds;
    private android.app.AlertDialog confirmation;
    private dev.loor.brand.Digits number;
    private Look.Menu menu;
    private record MenuState(PulseService.Result result,boolean paired,boolean phone,boolean waiting,boolean connection) {}
    private MenuState shownMenu;
    private boolean connectionPage,showingSync,more,managing;
    private boolean showingWorkout;
    private int size;
    private boolean pending, useWifi, night;
    private int mode = -1;
    private boolean record;
    private long shownRequest;
    private HeartServer shownLink;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        face = new FrameLayout(this);
        face.setBackgroundColor(Color.BLACK);
        face.setVisibility(View.GONE);
        dial = new Dial();
        face.addView(dial,new FrameLayout.LayoutParams(-1,-1));
        heading = label(MINT,true,1);
        value = label(WHITE,true,2);
        number = Look.digits(this,Look.dp(this,56));
        face.addView(number);
        metric = label(WHITE,true,1);
        detail = label(MUTED,false,2);
        cues=button();
        Look.click(cues,()->{
            PulseService running=PulseService.active;
            if(running!=null&&!running.closing&&running.recording!=null&&running.recording.cues!=null){
                running.recording.cues.togglePause();
                render();
            }
        });

        cancel = button();
        action = button();
        face.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->{
            int diameter=Math.min(r-l,b-t);
            if(diameter>0&&(r-l!=oldR-oldL||b-t!=oldB-oldT)){
                size=diameter;
                layoutFace();
            }
        });
        Look.click(cancel,()->{
            var s=PulseService.active;
            if(mode==2&&s!=null&&s.link!=null&&s.link==shownLink)s.link.decline(shownRequest);
        });
        face.setFocusableInTouchMode(true);
        face.setOnGenericMotionListener((v,event)->{
            if(!showingWorkout||event.getAction()!=MotionEvent.ACTION_SCROLL||
                    !event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER))return false;
            metricIndex+=event.getAxisValue(MotionEvent.AXIS_SCROLL)<0?1:-1;
            render();
            return true;
        });
        Look.click(action,() -> {
            PulseService running = PulseService.active;
            if(running!=null&&running.closing){moveTaskToBack(true);return;}
            if (mode == 2 && running != null && running.link!=null && running.link == shownLink && running.link.waiting()) running.link.approve(shownRequest);
            else if (mode == 1 || mode == 3) stop();
            render();
        });
        menu = new Look.Menu(this);
        var root = new FrameLayout(this);
        root.addView(face); root.addView(menu.scroll);
        setContentView(root);
        if (saved != null) { pending = saved.getBoolean("pending"); useWifi = saved.getBoolean("wifi"); night = saved.getBoolean("night"); record = pending && saved.getBoolean("record"); }
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putBoolean("pending", pending); b.putBoolean("wifi",useWifi); b.putBoolean("night",night); b.putBoolean("record",record);
    }
    private final class Dial extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track=new RectF(), hairline=new RectF();
        private float diameter, sweep;
        private int tone=MINT;

        Dial(){super(MainActivity.this);}

        @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
            diameter=Math.min(width,height);
            float cx=width/2f, cy=height/2f, radius=diameter*.462f;
            track.set(cx-radius,cy-radius,cx+radius,cy+radius);
            hairline.set(track);
            hairline.inset(diameter*.024f,diameter*.024f);
        }
        void indicator(int color,float degrees){
            if(tone==color&&sweep==degrees)return;
            tone=color;
            sweep=degrees;
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas){
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Look.TRACK);
            paint.setStrokeWidth(Math.max(1,diameter*.003f));
            canvas.drawOval(hairline,paint);
            paint.setStrokeWidth(diameter*.018f);
            canvas.drawOval(track,paint);
            if(sweep<=0)return;
            paint.setColor(tone);
            if(sweep>=360)canvas.drawOval(track,paint);
            else canvas.drawArc(track,-90,sweep,false,paint);
        }
    }
    private int px(float f){return Math.round(size*f);}
    private FrameLayout.LayoutParams box(int top,int height,float width){
        var p=new FrameLayout.LayoutParams(px(width),height,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        p.topMargin=top;
        return p;
    }
    private TextView label(int tint,boolean strong,int lines){
        var text=new TextView(this);
        text.setGravity(Gravity.CENTER);
        text.setTextColor(tint);
        text.setTypeface(Look.face(this,strong));
        text.setIncludeFontPadding(false);
        text.setMaxLines(lines);
        face.addView(text);
        return text;
    }
    private void fit(TextView text,float min,float max){
        text.setAutoSizeTextTypeUniformWithConfiguration(Math.max(1,px(min)),Math.max(2,px(max)),1,TypedValue.COMPLEX_UNIT_PX);
    }
    private Button button(){
        var b=new Button(this);
        b.setAllCaps(false);
        b.setPadding(0,0,0,0);
        b.setTypeface(Look.face(this,true));
        b.setMaxLines(1);
        face.addView(b);
        return b;
    }
    private void layoutFace(){
        if(size==0)return;
        int inset=(face.getHeight()-size)/2;
        int actionHeight=Math.max(Look.dp(this,48),px(.18f));
        int actionTop=inset+Math.min(px(.68f),px(.91f)-actionHeight);
        int start=inset+px(.125f);
        int available=actionTop-start-Look.dp(this,3);
        int readout= start+Math.round(available*.19f);
        int unit= start+Math.round(available*.60f);
        int status=start+Math.round(available*.75f);
        boolean approval=mode==2;
        cues.setVisibility(showingCues?View.VISIBLE:View.GONE);
        if(showingCues){
            int cueTop=actionTop-actionHeight-Look.dp(this,3);
            style(cues,"Cues on",Look.TINT,cueTop,actionHeight,px(.62f),0);
            unit=cueTop;
            status=unit;
            available=unit-start;
        }
        heading.setLayoutParams(box(start,readout-start,.66f));
        number.setLayoutParams(box(readout,unit-readout,.75f));
        value.setLayoutParams(box(readout,unit-readout,.76f));
        metric.setLayoutParams(box(unit,status-unit,.77f));
        int detailTop=approval?unit:status;
        detail.setLayoutParams(box(detailTop,start+available-detailTop,.76f));
        fit(heading,.048f,.077f);
        fit(value,approval?.05f:.070f,.11f);
        fit(metric,.045f,.066f);
        fit(detail,.04f,.063f);
        cancel.setVisibility(approval?View.VISIBLE:View.GONE);
        PulseService session=PulseService.active;
        if(approval){
            int halfWidth=Math.max(Look.dp(this,48),px(.28f));
            int shift=(halfWidth+Look.dp(this,5))/2;
            style(cancel,"Decline",Look.TINT,actionTop,actionHeight,halfWidth,-shift);
            style(action,"Allow",AMBER,actionTop,actionHeight,halfWidth,shift);
        }else if(session!=null&&session.closing){
            style(action,"Hide",Look.TINT,actionTop,actionHeight,px(.50f),0);
        }else style(action,session!=null&&session.collect?"End recording":"End sharing",
                Look.STOP,actionTop,actionHeight,px(.64f),0);
    }
    private void style(Button b,String title,int color,int top,int height,int width,int shift){
        Look.pill(b,color,color==Look.TINT?Look.INK:Look.ON_ACCENT,size);
        b.setText(title);
        fit(b,.046f,.073f);
        b.setTranslationX(shift);
        var lp=new FrameLayout.LayoutParams(Math.max(width,Look.dp(this,48)),height,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        lp.topMargin=top;
        b.setLayoutParams(lp);
    }
    private record Shortcut(String name,String label,String description,int icon,int tone,Runnable action){}
    private void shortcuts(boolean phone,boolean waiting){
        var items=new ArrayList<Shortcut>();
        items.add(new Shortcut("Live","Live","Live pulse",R.drawable.menu_live,Look.GLASS,()->begin(true,false,false)));
        items.add(new Shortcut("Sleep","Sleep","Record sleep",R.drawable.menu_moon,0xffc8b8ff,()->begin(true,true,true)));
        if(phone)items.add(new Shortcut("Strength","Lift","Strength training",R.drawable.menu_strength,Look.GLASS,()->open(StrengthActivity.class)));
        if(BuildConfig.HAS_SAMSUNG){
            items.add(new Shortcut("ECG","ECG","Record ECG",R.drawable.menu_ecg,Look.GLASS,()->{
                if(PulseService.active==null&&!pending)
                    startActivity(new Intent(this,DirectActivity.class).putExtra("ecg",true));
            }));
            items.add(new Shortcut("Oxygen","Oxygen","Blood oxygen",R.drawable.menu_drop,Look.ACCENT,()->open(DirectActivity.class)));
        }
        items.add(new Shortcut("All-day","All-day","All-day pulse",R.drawable.menu_day,Look.GLASS,()->open(DayPulseSettings.class)));
        items.add(new Shortcut("Record","Record","Record day",R.drawable.menu_record,0xffffcd85,()->begin(true,true,false)));
        var prefs=getPreferences(MODE_PRIVATE);
        var pins=new java.util.HashSet<>(prefs.getStringSet("favorites",java.util.Set.of()));
        items.sort(java.util.Comparator.comparing(item->!pins.contains(item.name())));
        var keys=new ArrayList<View>();
        // Mac has no Lift and community builds omit the two Samsung sensors.
        int split=Math.min(5,items.size());
        // Keep All-day and Record reachable on the secondary page even
        // when a favorite or a smaller flavor has promoted one to Home.
        var page=new ArrayList<>(items.subList(more?split:0,more?items.size():split));
        if(more)for(var item:items){
            if(page.size()==2)break;
            if((item.name().equals("Record")||item.name().equals("All-day"))&&!page.contains(item))page.add(item);
        }
        for(var item:page){
            boolean pinned=pins.contains(item.name());
            var tile=menu.iconKey(item.icon(),item.tone(),item.label(),item==items.get(0),item.action());
            keys.add(tile);
            tile.setContentDescription(item.description()+(pinned?", pinned, hold to unpin":", hold to pin"));
            tile.setOnLongClickListener(v->{
                if(pinned)pins.remove(item.name());else pins.add(item.name());
                prefs.edit().putStringSet("favorites",pins).apply();
                Toast.makeText(this,pinned?"Unpinned":"Pinned",Toast.LENGTH_SHORT).show();
                shownMenu=null;
                showMenu();
                return true;
            });
        }
        if(more){
            var sleep=menu.iconKey(R.drawable.menu_sliders,Look.SOFT,"Sleep",false,()->open(NightSettings.class));
            sleep.setContentDescription("Sleep settings");
            keys.add(sleep);
            var share=menu.iconKey(R.drawable.menu_bluetooth,Look.ACCENT,"Share",false,()->begin(false,false,false));
            share.setContentDescription("Share pulse over Bluetooth");
            keys.add(share);
            var link=menu.iconKey(phone?R.drawable.menu_phone:R.drawable.menu_computer,waiting?Look.WARN:Look.GLASS,"Connect",false,()->changePage(true));
            link.setContentDescription("Connection and receiver settings");
            keys.add(link);
            var back=menu.iconKey(R.drawable.menu_next,Look.SOFT,waiting?"Sync":"Back",waiting,waiting?this::retrySync:this::toggleMore);
            if(waiting)Look.pill(back,Look.WARN,Look.ON_ACCENT,Look.dp(this,18));
            keys.add(back);
        }else{
            if(keys.size()<5){
                var share=menu.iconKey(R.drawable.menu_bluetooth,Look.ACCENT,"Share",false,()->begin(false,false,false));
                share.setContentDescription("Share pulse over Bluetooth");
                keys.add(share);
            }
            var next=menu.iconKey(R.drawable.menu_sliders,Look.SOFT,"More",waiting,this::toggleMore);
            next.setContentDescription("More actions");
            if(waiting){
                Look.pill(next,Look.WARN,Look.ON_ACCENT,Look.dp(this,18));
                next.setContentDescription("More actions, hold to retry pending sync");
                next.setOnLongClickListener(v->{retrySync();return true;});
            }
            keys.add(next);
        }
        menu.iconGrid(keys.toArray(new View[0]));
    }
    private void toggleMore(){more=!more;shownMenu=null;showMenu();}
    private void showMenu(){
        var result=PulseService.result;
        String message=result.text();
        boolean paired=NightSchedule.paired(this);
        boolean phone=Look.toPhone(this), waiting=!WifiLink.drained(getDir("outbox",0));
        if(!paired)connectionPage=managing=false;
        var state=new MenuState(result,paired,phone,waiting,connectionPage);
        if(state.equals(shownMenu))return;
        menu.clear(shownMenu!=null&&shownMenu.connection()==connectionPage);
        shownMenu=state;
        boolean saved=result.outcome()==PulseService.Outcome.SAVED;
        if(connectionPage){
            connection(phone,waiting,saved);
            return;
        }
        menu.fixed();
        if(result.outcome()==PulseService.Outcome.ERROR&&result!=dismissed){
            menu.alert(message);
            if(permissionRetry!=null)menu.pair("Retry",permissionRetry,"Back",()->dismiss(result));
            else menu.single("Back",false,()->dismiss(result));
            return;
        }
        if(!paired){
            if(more){
                menu.title("Share pulse");
                menu.pair("Share",()->begin(false,false,false),"Back",this::toggleMore);
            }else{
                menu.title("BodyReadout");
                menu.pair("Pair",()->open(PhonePair.class),"Watch only",()->open(DayPulseSettings.class));
                menu.single("More",false,this::toggleMore);
            }
            return;
        }
        menu.line("● "+(phone?"Phone":"Mac")+(waiting?" · Sync":""),waiting?Look.WARN:Look.GLASS,11);
        shortcuts(phone,waiting);
    }
    private PulseService.Result dismissed;
    private void dismiss(PulseService.Result result){dismissed=result;shownMenu=null;showMenu();}
    private void retrySync(){
        if(!PhonePair.idle(this))return;
        try{startForegroundService(new Intent(this,PulseService.class).setAction("SYNC_ONLY"));}
        catch(RuntimeException unavailable){
            Look.error(menu.scroll);
            Toast.makeText(this,"Sync unavailable · Try again",Toast.LENGTH_SHORT).show();
        }
    }
    private final Runnable desktopTimer=new Runnable(){
        public void run(){
            if(!connectionPage||mode!=0||visible.get()!=MainActivity.this)return;
            long left=SetupActivity.remaining();
            if(left==0){
                shownMenu=null;
                showMenu();
                return;
            }
            desktopClock.setText(WorkoutScreen.clock(left));
            menu.progress(left/120f);
            face.postDelayed(this,1000);
        }
    };
    private TextView desktopClock;
    private void changePage(boolean connection){
        face.removeCallbacks(desktopTimer);
        if(!connection)SetupActivity.cancelDesktop();
        managing=more=false;
        connectionPage=connection;
        shownMenu=null;
        showMenu();
    }
    @Override public void onBackPressed(){
        if(connectionPage&&mode==0)changePage(managing);
        else if(more&&mode==0)toggleMore();
        else super.onBackPressed();
    }
    private void connection(boolean phone,boolean waiting,boolean saved){
        face.removeCallbacks(desktopTimer);
        if(phone&&SetupActivity.remaining()>0){
            menu.fixed();
            menu.cap("Waiting for Mac",Look.INK);
            desktopClock=menu.line("2:00",Look.GLASS,32);
            menu.body("Phone stays paired until setup succeeds.");
            menu.button("Cancel",false,()->changePage(false));
            face.post(desktopTimer);
            return;
        }
        menu.fixed();
        if(!managing){
            menu.cap(phone?"Phone":"Mac",Look.INK);
            menu.cap(waiting?"Pending":saved?Look.saved(this):"Up to date",waiting?Look.WARN:Look.GLASS);
            var files=getDir("outbox",0).listFiles(NightBlock::queued);
            menu.line(waiting?(files==null?"…":Integer.toString(files.length)):"✓",waiting?Look.WARN:Look.GLASS,26);
            menu.pair("Retry",this::retrySync,"Done",()->changePage(false)).setEnabled(waiting);
            menu.row(64,menu.key("Manage",false,()->{managing=true;shownMenu=null;showMenu();}));
            return;
        }
        menu.cap("v"+BuildConfig.VERSION_NAME,Look.SOFT);
        if(!phone){
            menu.pair("Switch",()->open(PhonePair.class),"Done",()->changePage(false))
                .setContentDescription("Switch to phone");
            return;
        }
        if(!PhoneRadio.permitted(this))menu.single("Allow Bluetooth",true,()->requestPermissions(
            new String[]{Manifest.permission.BLUETOOTH_CONNECT},19));
        menu.pair("Update link",()->open(PhonePair.class),"Switch to Mac",()->new android.app.AlertDialog.Builder(this)
            .setTitle("Allow desktop setup?")
            .setMessage("Allow your Mac to replace this phone as receiver within two minutes?")
            .setNegativeButton("Cancel",null).setPositiveButton("Allow",(dialog,i)->{
                if(PhonePair.idle(this)&&WifiLink.drained(getDir("outbox",0))){
                    SetupActivity.allowDesktop();
                    managing=false;
                    shownMenu=null;
                    showMenu();
                }else Toast.makeText(this,"Finish syncing first.",Toast.LENGTH_LONG).show();
            }).show());
        menu.row(60,menu.key("Done",false,()->changePage(false)));
    }
    private void open(Class<?> screen) {
        if (PulseService.active==null && !pending) startActivity(new Intent(this,screen));
    }
    private void begin(boolean wifi, boolean keep, boolean sleeping) {
        if (PulseService.active!=null || pending) return;
        record=keep; night=sleeping; start(wifi);
    }
    private void put(String text) {
        boolean digits=text.matches("[0-9:-]+");
        number.setVisibility(digits?View.VISIBLE:View.GONE); value.setVisibility(digits?View.GONE:View.VISIBLE);
        if (digits) number.set(text); else value.setText(text);
    }
    private void start(boolean wifi) {
        useWifi = wifi;
        if (pending) return;
        pending = true;
        ArrayList<String> missing = new ArrayList<>();
        for (String p : useWifi ? new String[]{permissions[0]} : permissions)
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (record && !night && wifi && !getPreferences(MODE_PRIVATE).contains("askedActivity")
            && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACTIVITY_RECOGNITION);
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedActivity",true).apply();
        }
        if (!missing.isEmpty()) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
            requestPermissions(missing.toArray(new String[0]), 8);
        } else launch();
    }
    private Runnable permissionRetry;
    private void launch() {
        permissionRetry=null;
        if (!hasWindowFocus()) return;
        pending = false;
        for (String p : useWifi ? new String[]{permissions[0]} : permissions) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                boolean wifi=useWifi,keep=record,sleeping=night;
                permissionRetry=()->begin(wifi,keep,sleeping);
                PulseService.result=new PulseService.Result(PulseService.Outcome.ERROR,p.equals(permissions[0])?"Allow heart rate":"Allow nearby devices"); render();
                return;
            }
        }
        try { startForegroundService(new Intent(this, PulseService.class).putExtra("wifi",useWifi).putExtra("night",night).putExtra("record",record)); }
        catch (RuntimeException e) { PulseService.result=new PulseService.Result(PulseService.Outcome.ERROR,"Couldn’t start · Try again"); render(); }
    }
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] grants) {
        super.onRequestPermissionsResult(request,names,grants);
        if(request==19){
            shownMenu=null;
            if(PhoneRadio.permitted(this)){
                RecoveryJob.schedule(this);
                if(DayPulseService.active!=null)DayPulseService.active.sync();
            }
            scheduleRedraw();
        }
        if (request == 8 && pending) launch();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && pending) launch();
        if(focused&&visible.get()==this)scheduleRedraw();
    }
    private void stop() {
        PulseService s = PulseService.active;
        if(s==null||s.closing)return;
        if(s.collect||s.workoutId!=null){
            if(confirmation!=null&&confirmation.isShowing())return;
            confirmation=new android.app.AlertDialog.Builder(this)
                .setTitle(s.collect?"End recording?":"End sharing?")
                .setNegativeButton("Continue",null)
                .setPositiveButton(s.collect?"End recording":"End sharing",(d,i)->{
                    if(PulseService.active==s&&!s.closing)s.stopSession();
                }).show();
        }else s.stopSession();
        render();
    }
    // Service and activity callbacks share the main looper. No timer on idle menus.
    private static WeakReference<MainActivity> visible=new WeakReference<>(null);
    static void savedOnWatch(){
        var a=visible.get();
        if(a!=null)Look.complete(a.face);
    }
    static void stateChanged(){
        MainActivity a=visible.get();
        if(a!=null)a.scheduleRedraw();
    }
    private void scheduleRedraw(){
        face.removeCallbacks(redraw);
        face.post(redraw);
    }
    private final Runnable redraw = new Runnable() {
        public void run() {
            if(visible.get()!=MainActivity.this)return;
            PulseService s=PulseService.active;
            if(s==null || s.waiting() || (s.closing&&!hasWindowFocus())){render();return;}
            long elapsed=s.trial!=null && s.trial.validation && s.recording!=null
                ? s.recording.elapsedMs() : PulseService.now()-s.start;
            render();
            face.postDelayed(this,1000-elapsed%1000);
        }
    };
    @Override protected void onResume() { super.onResume(); visible=new WeakReference<>(this); shownMenu=null; scheduleRedraw();
        var prefs=getSharedPreferences("mac",0);
        if(!pending&&Look.toPhone(this)&&!PhoneRadio.permitted(this)&&!prefs.getBoolean("nearbyAsked",false)){
            prefs.edit().putBoolean("nearbyAsked",true).apply();
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},19);
        } }
    @Override protected void onPause() {
        if(visible.get()==this)visible.clear();
        face.removeCallbacks(redraw);
        face.removeCallbacks(desktopTimer);
        super.onPause();
    }

    private void render() {
        PulseService s = PulseService.active;
        boolean checking=s!=null&&!s.closing&&s.trial!=null&&s.trial.validation&&s.recording!=null;
        boolean keep=checking && BreathClock.keepDisplay(s.remoteId!=null,s.recording.elapsedMs());
        if(face.getKeepScreenOn()!=keep)face.setKeepScreenOn(keep);
        int next = s == null ? 0 : s.waiting() ? 2 : s.sharing() ? 3 : 1;
        menu.scroll.setVisibility(next==0?View.VISIBLE:View.GONE);
        face.setVisibility(next==0?View.GONE:View.VISIBLE);
        if((s==null||s.closing)&&confirmation!=null)confirmation.dismiss();
        if(next==0){
            metricIndex=0;
            lastFrame=null;
            mode=0;
            showMenu();
            return;
        }
        record=false;
        permissionRetry=null;
        shownMenu=null;
        more=managing=connectionPage=false;
        boolean workout=s.workoutId!=null;
        boolean hasCues=!checking&&!s.closing&&s.recording!=null&&s.recording.cues!=null;
        if("CONFIRM_END".equals(getIntent().getAction())){
            getIntent().setAction(null);
            if(!s.closing&&(s.collect||workout)&&s.start==getIntent().getLongExtra("session",-1)){stop();return;}
        }
        if(next!=mode||showingCues!=hasCues||showingSync!=s.closing||showingWorkout!=workout){
            mode=next;
            showingSync=s.closing;
            showingWorkout=workout;
            showingCues=hasCues;
            if(workout)face.requestFocus();
            layoutFace();
        }

        heading.setTextColor(mode==2?AMBER:MINT);
        if(mode==2){
            shownLink=s.link;
            shownRequest=shownLink.peers.request();
            dial.indicator(AMBER,360);
            heading.setText(shownLink.peers.changed()?"Switch receiver?":"Share pulse?");
            put(shownLink.identity());
            metric.setText("");
            detail.setText("Only allow a device\nyou recognize");
            return;
        }
        long t=PulseService.now(), seconds=(t-s.start)/1000;
        int bpm=s.signal.current(t);
        if(s.closing){
            dial.indicator(Look.ACCENT,80);
            heading.setText(s.written?"✓ Saved on watch":"Finishing");
            put(s.written?"Syncing":"Saving…");
            metric.setText("");
            detail.setText(s.written?(s.wifi!=null?s.wifi.status:"To "+Look.target(this)):"");
            return;
        }
        if(checking){
            long elapsed=s.recording.elapsedMs();
            int stage=BreathClock.stage(elapsed), left=BreathClock.remaining(elapsed);
            int tone=stage==2?AMBER:MINT;
            long duration=stage==0?BreathClock.READY:BreathClock.MINUTE;
            long end=BreathClock.READY+Math.min(2,stage)*BreathClock.MINUTE;
            dial.indicator(tone,Math.max(0,Math.min(360,360f*(end-elapsed)/duration)));
            heading.setText(stage==0?"Ready":stage==3?"Done":"Count "+stage+"/2");
            heading.setTextColor(tone);
            put(String.format(Locale.US,"%d:%02d",left/60,left%60));
            number.setContentDescription(left+" seconds remaining");
            metric.setText(switch(stage){
                case 0 -> "Rest your arm";
                case 1 -> "Count breaths";
                case 2 -> "Count breaths";
                default -> "Check complete";
            });
            detail.setText("");
            return;
        }
        if(workout&&s.wifi==null){
            dial.indicator(Look.ACCENT,80);
            heading.setText("Workout");
            put("---");
            number.setContentDescription("No reading yet");
            metric.setText("BPM");
            detail.setText("Checking your wrist");
            return;
        }
        boolean sharing=mode==3;
        boolean active=bpm>0;
        dial.indicator(active?MINT:Look.ACCENT,active?360:80);
        put(bpm>0?Integer.toString(bpm):"---");
        number.setContentDescription(bpm>0?bpm+" beats per minute":"Finding pulse");
        metric.setText(bpm>0?"♥ BPM":seconds>=30?"Adjust watch":"Finding pulse");
        if(workout){
            var screen=s.workoutScreen;
            String state=screen==null?"Connecting":screen.status(t,sharing);
            heading.setText((state.equals("Recording")?"● ":state.equals("Paused")?"Ⅱ ":"")+state);
            // Freeze the last rendered second when a live frame goes stale.
            // A new authoritative frame (including pause) always replaces it.
            if(screen!=lastFrame||"Recording".equals(state)){
                shownSeconds=screen==null?0:screen.seconds(t,sharing);
                lastFrame=screen;
            }
            seconds=screen==null?0:shownSeconds;
            metric.setText((bpm>0?"BPM":"Finding pulse")+" · "+WorkoutScreen.clock(seconds));
            detail.setText(screen==null?"Workout":state.equals("Recording")&&!screen.metrics().isBlank()
                ?screen.metric(t,sharing,metricIndex):screen.machine());

            return;
        }
        if(s.trial!=null)heading.setText(s.trial.phase==0?"Baseline":"Sensor test");
        else if(s.collect)heading.setText("● Recording");
        else heading.setText(sharing?"Sharing":s.wifi!=null?"Live":s.link.ready()?"Ready":"Starting");
        String clock=WorkoutScreen.clock(seconds);
        String transport=s.night&&s.wifi==null?s.nightStatus(t):s.wifi!=null?s.wifi.status:sharing?"Bluetooth":"Waiting for device";
        if(s.night&&s.trial==null){
            heading.setText(s.recording!=null&&s.recording.beats!=null&&s.recording.beats.good>0?"☾ Sleep + beats":"☾ Sleep");
            put(WorkoutScreen.clock(seconds));
            number.setContentDescription("Recording "+WorkoutScreen.clock(seconds));
            dial.indicator(MUTED,0);
            if(hasCues){
                var reminder=s.recording.cues;
                cues.setText(reminder.status());
                cues.setContentDescription(reminder.description());
            }
            metric.setText(hasCues?"":"Recording");
            detail.setText(hasCues?"":transport);
        }else if(s.collect&&!s.night&&Signal.LIFETIME-(t-s.start)<=300000)
            detail.setText(clock+" · Ends at 3 h");
        else detail.setText(clock+" · "+transport);
    }
}
