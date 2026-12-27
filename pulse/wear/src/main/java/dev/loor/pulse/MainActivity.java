package dev.loor.pulse;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.Locale;
import java.lang.ref.WeakReference;

public final class MainActivity extends Activity {
    static final int MINT=Look.GLASS, AMBER=Look.WARN, WHITE=Look.INK, MUTED=Look.SOFT;
    private final String[] permissions = {
        Build.VERSION.SDK_INT >= 36 ? "android.permission.health.READ_HEART_RATE" : Manifest.permission.BODY_SENSORS,
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT
    };
    private FrameLayout face;
    private TextView heading, value, detail;
    private Button action, cancel;
    private dev.loor.brand.Digits number;
    private Look.Menu menu;
    private String shownMessage;
    private int size;
    private boolean pending, useWifi, paired, night;
    private int mode = -1;
    private boolean record;
    private long shownRequest;
    private HeartServer shownLink;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        paired = getSharedPreferences("mac",MODE_PRIVATE).contains("token");
        size = getResources().getDisplayMetrics().widthPixels;
        face = new FrameLayout(this);
        face.setBackgroundColor(0xff000000);
        face.addView(new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            final float s = size * .032f;
            final RectF ring = new RectF(s,s,size-s,size-s);
            @Override protected void onDraw(Canvas canvas) {
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(size * .015f);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(Look.TRACK);

                canvas.drawArc(ring,125,290,false,p);
                p.setColor(mode == 2 ? AMBER : MINT);
                canvas.drawArc(ring, mode == 3 ? 125 : 252, mode == 3 ? 290 : 36,false,p);
            }
        });
        heading = label(.13f,.11f,.62f,.068f,MINT);
        value = label(.245f,.235f,.86f,.19f,WHITE);
        number = new dev.loor.brand.Digits(this,Look.GLASS,26,px(.235f));
        number.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        face.addView(number,box(.245f,.235f,.72f));
        detail = label(.495f,.17f,.87f,.062f,MUTED);
        action = button();
        cancel = button();
        cancel.setOnClickListener(v -> stop());
        action.setOnClickListener(v -> {
            PulseService running = PulseService.active;
            if (mode == 2 && running != null && running.link == shownLink && running.link.waiting()) running.link.approve(shownRequest);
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
    private int px(float f) { return Math.round(size*f); }
    private FrameLayout.LayoutParams box(float top, float h, float w) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(px(w),px(h),Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        p.topMargin=px(top);
        return p;
    }
    private TextView label(float top,float height,float width,float font,int tint) {
        TextView text = new TextView(this);
        text.setGravity(Gravity.CENTER);
        text.setTextColor(tint);
        text.setTypeface(Look.face(this,true));
        text.setTextSize(0,px(font));
        text.setIncludeFontPadding(false);
        face.addView(text,box(top,height,width));
        return text;
    }
    private Button button() {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(0,px(.077f));
        b.setPadding(0,0,0,0);
        b.setTypeface(Look.face(this,true));
        face.addView(b);
        return b;
    }
    private void style(Button b, String title, int color, int shift, float w) {
        Look.pill(b,color,Look.ON_ACCENT,size);
        b.setText(title);
        b.setTranslationX(shift);
        b.setLayoutParams(box(.69f,.19f,w));
    }
    /** Everything the watch can do, in words, when nothing is running. */
    private void showMenu() {
        String message=PulseService.message;
        if (message.equals(shownMessage)) return;
        shownMessage=message;
        menu.clear();
        menu.title("BodyReadout");
        if (!message.isEmpty()) menu.alert(message);
        if (!paired) {
            menu.body("Send your heart rate to a Mac near you.");
            menu.button("Share heart rate",true,()->begin(false,false,false));
            return;
        }
        menu.button("Live heart rate",true,()->begin(true,false,false));
        menu.button("Record my sleep",false,()->begin(true,true,true));
        menu.button("Record my day",false,()->begin(true,true,false));
        if (BuildConfig.HAS_SAMSUNG) menu.button("Blood oxygen",false,()->open(DirectActivity.class));
        menu.button("Sleep settings",false,()->open(NightSettings.class));
        menu.button("Use Bluetooth",false,()->begin(false,false,false));
        menu.body("Live heart rate goes to your Mac over Wi-Fi. Away from home, use Bluetooth.");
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
    private void launch() {
        if (!hasWindowFocus()) return;
        pending = false;
        for (String p : useWifi ? new String[]{permissions[0]} : permissions) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                PulseService.message = "Allow heart rate\nand nearby devices"; render();
                return;
            }
        }
        try { startForegroundService(new Intent(this, PulseService.class).putExtra("wifi",useWifi).putExtra("night",night).putExtra("record",record)); }
        catch (RuntimeException e) { PulseService.message = "Open app to retry"; render(); }
    }
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] grants) {
        super.onRequestPermissionsResult(request,names,grants);
        if (request == 8 && pending) launch();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && pending) launch();
    }
    private void stop() {
        PulseService s = PulseService.active;
        if (s != null) s.stopSession();
        render();
    }
    // Service and activity callbacks share the main looper. No timer on idle menus.
    private static WeakReference<MainActivity> visible=new WeakReference<>(null);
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
            if(s==null || s.waiting() || s.closing){render();return;}
            long elapsed=s.trial!=null && s.trial.validation && s.recording!=null
                ? s.recording.elapsedMs() : PulseService.now()-s.start;
            render();
            face.postDelayed(this,1000-elapsed%1000);
        }
    };
    @Override protected void onResume() { super.onResume(); visible=new WeakReference<>(this); scheduleRedraw(); }
    @Override protected void onPause() {
        if(visible.get()==this)visible.clear();
        face.removeCallbacks(redraw);
        super.onPause();
    }

    private void render() {
        PulseService s = PulseService.active;
        boolean checking=s!=null&&!s.closing&&s.trial!=null&&s.trial.validation&&s.recording!=null;
        boolean keep=checking && BreathClock.keepDisplay(s.remoteId!=null,s.recording.elapsedMs());
        if(face.getKeepScreenOn()!=keep)face.setKeepScreenOn(keep);
        int next = s == null ? 0 : s.waiting() ? 2 : s.sharing() ? 3 : 1;
        if (next != 0) { record=false; shownMessage=null; }
        menu.scroll.setVisibility(next==0?View.VISIBLE:View.GONE);
        face.setVisibility(next==0?View.GONE:View.VISIBLE);
        if (next==0) { mode=0; showMenu(); return; }
        if (next != mode) {
            mode = next;
            face.getChildAt(0).invalidate();
            heading.setTextColor(mode == 2 ? AMBER : MINT);
            value.setTextSize(0,px(.116f));
            cancel.setVisibility(mode == 2 ? View.VISIBLE : View.GONE);
            if (mode == 2) {
                cancel.setContentDescription("Stop");
                style(cancel,"Stop",Look.STOP,-px(.157f),.276f);
                style(action,"Allow",AMBER,px(.151f),.31f);
            } else style(action,"Stop",Look.STOP,0,.5f);
        }
        if (mode == 2) {
            shownLink = s.link;
            shownRequest = shownLink.peers.request();
            heading.setText("New connection");
            put(s.link.peers.changed() ? "Switch to it?" : "Share pulse?");
            detail.setText("Allow only if your\nMac is connecting");
        } else {
            if(s.workoutId!=null && s.wifi==null){
                heading.setText("Workout");
                put("---");number.setContentDescription("No reading yet");
                detail.setText("Checking your wrist");
                return;
            }
            long t = PulseService.now(), seconds = (t - s.start)/1000;
            int bpm = s.signal.current(t);
            if (s.closing) {
                heading.setText("Finishing");
                put("Saving…");
                detail.setText(s.retryPending()?"Kept on your watch\nWill try again":"Sending to your Mac");
                action.setText("Close");
                return;
            }
            if(checking){
                long elapsed=s.recording.elapsedMs();
                int stage=BreathClock.stage(elapsed), left=BreathClock.remaining(elapsed);
                heading.setText(stage==0?"Get ready":stage==3?"Finished":"Minute "+stage+" of 2");
                heading.setTextColor(stage==2?AMBER:MINT);
                put(String.format(Locale.US,"%d:%02d",left/60,left%60));
                number.setContentDescription(left+" seconds remaining");
                detail.setText(switch(stage){
                    case 0 -> "Rest your arm";
                    case 1 -> "Count breaths";
                    case 2 -> "New count";
                    default -> "Check complete";
                });
                return;
            }
            heading.setText(s.collect ? (s.night ? (s.recording!=null&&s.recording.beats!=null&&s.recording.beats.good>0?"Sleep and beats":"Sleep") : "Recording") : mode == 3 ? "Sharing" : s.wifi != null ? "Live" : s.link.ready() ? "Ready" : "Starting");
            if(s.trial!=null)heading.setText(s.trial.phase==0?"Baseline":"Sensor test");
            put(bpm > 0 ? Integer.toString(bpm) : "---");
            number.setContentDescription(bpm > 0 ? bpm+" beats per minute" : "No reading");
            String clock = seconds<3600 ? String.format(Locale.US,"%d:%02d",seconds/60,seconds%60)
                : String.format(Locale.US,"%d h %02d min",seconds/3600,seconds/60%60);
            detail.setText((bpm > 0 ? "Beats per minute" : "Finding your pulse") +
                    (s.night && s.wifi==null ? "\n" + clock + ", saved on watch" : s.wifi != null ? "\n" + clock + ", " + s.wifi.status : mode == 3 ? "\n" + clock + ", Bluetooth" : "\nWaiting for your Mac"));
        }
    }
}
