package dev.loor.pulse;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.Locale;
import java.lang.ref.WeakReference;

public final class MainActivity extends Activity {
    static final int MINT=0xff71fac5, AMBER=0xffffcd76, WHITE=0xfff5faf9, MUTED=0xffa0b8b4;
    private final String[] permissions = {
        Build.VERSION.SDK_INT >= 36 ? "android.permission.health.READ_HEART_RATE" : Manifest.permission.BODY_SENSORS,
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT
    };
    private FrameLayout face;
    private TextView heading, value, detail;
    private Button action, cancel, overnight;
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
        face.setBackgroundColor(0xff020909);
        face.addView(new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            final float s = size * .032f;
            final RectF ring = new RectF(s,s,size-s,size-s);
            @Override protected void onDraw(Canvas canvas) {
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(size * .015f);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0xff163331);

                canvas.drawArc(ring,125,290,false,p);
                p.setColor(mode == 2 ? AMBER : MINT);
                canvas.drawArc(ring, mode == 3 ? 125 : 252, mode == 3 ? 290 : 36,false,p);
            }
        });
        heading = label(.14f,.11f,.78f,.061f,MINT);
        heading.setLetterSpacing(.08f);
        value = label(.245f,.235f,.86f,.19f,WHITE);
        detail = label(.48f,.155f,.87f,.068f,MUTED);
        detail.setOnClickListener(v -> {
            if(mode!=0 || !paired || PulseService.active!=null || pending)return;
            startActivity(new Intent(this,record&&BuildConfig.HAS_SAMSUNG?DirectActivity.class:NightSettings.class));
        });
        action = button();
        cancel = button();
        overnight = button();
        overnight.setOnClickListener(v -> {
            if (PulseService.active != null || pending) return;
            if (!record) { night=false; start(false); }
            else { night=true; start(true); }
        });
        cancel.setOnClickListener(v -> { if (mode == 0 && paired) { record=!record; mode=-1; render(); } else stop(); });
        action.setOnClickListener(v -> {
            PulseService running = PulseService.active;
            if (mode == 0 && running == null) { night=false; start(paired); }
            else if (mode == 2 && running != null && running.link == shownLink && running.link.waiting()) running.link.approve(shownRequest);
            else if (mode == 1 || mode == 3) stop();
            render();
        });
        setContentView(face);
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
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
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
        b.setTextColor(0xff071513);
        face.addView(b);
        return b;
    }
    private void style(Button b, String title, int color, int shift, float w) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(size);
        b.setBackground(d);
        b.setText(title);
        b.setTranslationX(shift);
        b.setLayoutParams(box(.655f,.222f,w));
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
        if (next != 0) record=false;
        if (next != mode) {
            mode = next;
            face.getChildAt(0).invalidate();
            heading.setTextColor(mode == 2 ? AMBER : MINT);
            value.setTextSize(0,px(mode == 0 ? .144f : mode == 2 ? .116f : .195f));
            cancel.setVisibility(mode == 2 || (mode == 0 && paired) ? View.VISIBLE : View.GONE);
            boolean menu = mode == 0 && paired;
            overnight.setVisibility(menu ? View.VISIBLE : View.GONE);
            value.setVisibility(menu ? View.GONE : View.VISIBLE);
            detail.setLayoutParams(menu ? box(.23f,.16f,.77f) : box(.48f,.155f,.87f));
            boolean shortcut=menu;
            detail.setClickable(shortcut);
            detail.setTextColor(shortcut?MINT:MUTED);
            if(shortcut){
                GradientDrawable bg=new GradientDrawable();bg.setColor(0xff142c2d);bg.setCornerRadius(size);
                detail.setBackground(bg);
                detail.setLayoutParams(box(.235f,.143f,.72f));
                detail.setTextSize(0,px(.061f));
            }else{
                detail.setBackground(null);detail.setTextSize(0,px(.068f));
            }
            if (menu) {
                style(cancel,record ? "Back" : "Record",0xffaac3ce,0,.50f);
                style(action,record ? "Day" : "Wi-Fi",MINT,-px(.186f),.354f);
                style(overnight,record ? "Night" : "BLE",0xffbbbcff,px(.186f),.354f);
                action.setLayoutParams(box(.4f,.225f,.354f));
                overnight.setLayoutParams(box(.4f,.225f,.354f));
                cancel.setContentDescription(record ? "Back" : "Choose sensor recording mode");
            } else if (mode == 2) {
                cancel.setContentDescription("Stop");
                style(cancel,"Stop",0xffefaca3,-px(.157f),.276f);
                style(action,"Allow",AMBER,px(.151f),.31f);
            } else style(action,mode == 0 ? "Start" : "Stop",mode == 0 ? MINT : 0xffffaa9f,0,.56f);
        }
        if (mode == 0) {
            value.setContentDescription(null);
            heading.setText(record ? "RECORD" : paired ? "PULSE" : "WORKOUT");
            value.setText("Pulse");
            detail.setText(record&&BuildConfig.HAS_SAMSUNG ? "Blood oxygen  ›" : PulseService.message.isEmpty() ? (paired ? "Night setup  ›" : "Heart rate to Mac\nvia Bluetooth") : PulseService.message);
        } else if (mode == 2) {
            value.setContentDescription(null);
            shownLink = s.link;
            shownRequest = shownLink.peers.request();
            heading.setText(s.link.peers.changed() ? "NEW ADDRESS" : "NEW LINK");
            value.setText(s.link.peers.changed() ? "Switch link?" : "Share BPM?");
            detail.setText("Allow only if your\nMac is connecting");
        } else {
            if(s.workoutId!=null && s.wifi==null){
                heading.setText("WORKOUT");
                value.setText("–");
                detail.setText("Checking wrist contact");
                return;
            }
            long t = PulseService.now(), seconds = (t - s.start)/1000;
            int bpm = s.signal.current(t);
            if (s.closing) {
                heading.setText("FINISHING");
                value.setTextSize(0,px(.10f));
                value.setText("Syncing…");
                detail.setText(s.retryPending()?"On watch · Retry pending":"Saving to Mac");
                action.setText("Close");
                return;
            }
            if(checking){
                long elapsed=s.recording.elapsedMs();
                int stage=BreathClock.stage(elapsed), left=BreathClock.remaining(elapsed);
                heading.setText(stage==0?"GET READY":stage==3?"FINISHED":"MINUTE "+stage+" / 2");
                heading.setTextColor(stage==2?AMBER:MINT);
                value.setTextSize(0,px(.168f));
                value.setText(String.format(Locale.US,"%d:%02d",left/60,left%60));
                value.setContentDescription(left+" seconds remaining");
                detail.setText(switch(stage){
                    case 0 -> "Rest your arm";
                    case 1 -> "Count breaths";
                    case 2 -> "New count";
                    default -> "Check complete";
                });
                return;
            }
            heading.setText(s.collect ? (s.night ? (s.recording!=null&&s.recording.beats!=null&&s.recording.beats.good>0?"NIGHT + IBI":"NIGHT") : "RECORDING") : mode == 3 ? "SHARING" : s.wifi != null ? "WI-FI" : s.link.ready() ? "READY" : "STARTING");
            if(s.trial!=null)heading.setText(s.trial.phase==0?"BASELINE":"PPG TEST");
            value.setText(bpm > 0 ? Integer.toString(bpm) : "–");
            value.setContentDescription(bpm > 0 ? bpm+" beats per minute" : "No reading");
            String clock = String.format(Locale.US,"%02d:%02d",seconds/60,seconds%60);
            detail.setText((bpm > 0 ? "BPM   ·   " : "Finding pulse   ") + clock +
                    (s.night && s.wifi==null ? "\nSaved on watch" : s.wifi != null ? "\n" + s.wifi.status : mode == 3 ? "\nBluetooth linked" : "\nWaiting for Mac"));
        }
    }
}
