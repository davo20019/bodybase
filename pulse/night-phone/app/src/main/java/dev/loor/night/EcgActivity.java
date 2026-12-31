package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.Executors;
import static dev.loor.night.NightUi.*;

/** User-selected chest ECG sessions and local replay. Leaving this screen stops only discovery. */
@SuppressLint("MissingPermission")
public final class EcgActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Set<String> found=new HashSet<>();
    private final java.util.concurrent.ExecutorService disk=Executors.newSingleThreadExecutor();
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private NightUi ui;
    private LinearLayout choices,history;
    private TextView status,stats,search,stop,delete,automatic;
    private boolean choosingAutomatic;
    private Trace trace;
    private SeekBar seek;
    private File selected;
    private int revision;
    private EcgService.State shown;
    private final Runnable tick=new Runnable(){
        public void run(){
            var state=EcgService.state;
            if(state!=shown){
                if(shown==null||state.active()!=shown.active()||state.recording()!=shown.recording())
                    reset(state.active());
                shown=state;
                if(selected==null){
                    status.setText(state.message());
                    show(state.window());
                }
            }
            main.postDelayed(this,350);
        }
    };
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(PhoneHost.redirect(this))return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui=new NightUi(this);
        var root=ui.stack(false);ui.insets(root);ui.topBar(root,"Chest ECG",null,null);
        var scroll=new ScrollView(this);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        var body=ui.stack(false);scroll.addView(body);ui.pad(body,20,12);
        ui.note(body,"Polar H10 ECG and Bluetooth RR intervals · For personal review only",4);
        var card=ui.group(body,16);ui.pad(card,16,16);
        status=ui.text("",BODY+1,INK,true);card.addView(status,ui.full(0));
        trace=new Trace();card.addView(trace,ui.size(-1,ui.dp(138)));
        stats=ui.note(card,"",6);
        seek=new SeekBar(this);
        seek.setContentDescription("Position in recorded seconds");
        card.addView(seek,ui.full(10));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){if(selected!=null)review(selected,s.getProgress());}
            public void onProgressChanged(SeekBar s,int second,boolean user){
                if(user){
                    if(!s.isPressed()&&selected!=null)review(selected,second);
                    else status.setText("Recorded time · "+duration(second));
                }
            }
        });
        delete=ui.stopButton("Delete recording",false);
        delete.setOnClickListener(v->confirmDelete());card.addView(delete,ui.full(12));
        automatic=ui.button("Record automatically",true);body.addView(automatic,ui.full(14));
        automatic.setOnClickListener(v->{choosingAutomatic=true;permissions();});
        ui.note(body,"Automatic ECG starts when your selected H10 detects skin contact, even outside workouts. It saves after 10 seconds without contact or 30 seconds without a signal, then waits for the next wear.",10);
        choices=ui.group(body,12);
        search=ui.button("Start a manual session",false);body.addView(search,ui.full(14));
        search.setOnClickListener(v->{choosingAutomatic=false;permissions();});
        stop=ui.stopButton("Stop session",true);body.addView(stop,ui.full(14));
        stop.setOnClickListener(v->{
            if(EcgService.state.active())startService(new Intent(this,EcgService.class).setAction(EcgService.STOP));
            else{EcgService.disable(this);reset(false);status.setText("Automatic ECG off");}
        });
        ui.note(body,"Keep your phone nearby. Brief interruptions leave gaps. Manual sessions end when you tap Stop session. Workout sensors can save separate RR intervals. Recordings stay on this phone until deleted. You can share them through Assistant access.",12);
        ui.note(body,"This recorder does not detect arrhythmias or send medical alerts.",8);
        history=ui.stack(false);body.addView(history,ui.full(0));
        setContentView(root);
    }
    @Override protected void onStart(){
        super.onStart();
        if(GuestMode.get(this).state().active()){
            Toast.makeText(this,"Chest ECG is unavailable in Guest Mode.",Toast.LENGTH_SHORT).show();
            finish();return;
        }
        EcgService.restore(this);
        shown=null;
        tick.run();
    }
    @Override protected void onStop(){
        main.removeCallbacks(tick);
        endScan();
        revision++;
        super.onStop();
    }
    @Override protected void onDestroy(){disk.shutdownNow();super.onDestroy();}

    private void reset(boolean active){
        endScan();
        revision++;
        selected=null;
        seek.setVisibility(View.GONE);
        delete.setVisibility(View.GONE);
        boolean auto=active?EcgService.state.automatic():EcgService.enabled(this);
        stop.setVisibility(active||auto?View.VISIBLE:View.GONE);
        stop.setText(auto?"Turn off automatic ECG":"Stop session");
        automatic.setVisibility(active?View.GONE:View.VISIBLE);
        automatic.setText(auto?"Resume automatic ECG":EcgService.workoutStrap(this)!=null?
            "Record automatically with workout H10":"Choose H10 for automatic ECG");
        search.setVisibility(active||auto?View.GONE:View.VISIBLE);
        choices.removeAllViews();choices.setVisibility(View.GONE);
        history.removeAllViews();
        show(null);
        boolean busy=active&&(!auto||EcgService.state.recording());
        history.setVisibility(busy?View.GONE:View.VISIBLE);
        if(busy)return;
        File[] files=EcgService.folder(this).listFiles((dir,name)->name.matches("[0-9]+[.](ecg|rr)"));
        if(files==null||files.length==0)return;
        Arrays.sort(files,Comparator.reverseOrder());
        ui.heading(history,"Saved on this phone",false);
        var group=ui.group(history,10);
        for(File file:files){
            long time=Long.parseLong(file.getName().split("[.]")[0]);
            ui.row(group,R.drawable.ic_health,ACCENT,android.text.format.DateUtils.formatDateTime(this,time,
                android.text.format.DateUtils.FORMAT_SHOW_DATE|android.text.format.DateUtils.FORMAT_SHOW_TIME),
                (file.getName().endsWith(".rr")?"Workout RR · ":"ECG · ")+android.text.format.Formatter.formatShortFileSize(this,file.length()),v->{
                    endScan();
                    choices.setVisibility(View.GONE);
                    review(file,0);
                    status.requestRectangleOnScreen(new Rect(0,0,status.getWidth(),status.getHeight()));
                });
        }
    }
    private void permissions(){
        String[] perms=Build.VERSION.SDK_INT>=33?
            new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.POST_NOTIFICATIONS}:
            new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT};
        for(String p:perms)if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(perms,1);return;
        }
        choose();
    }
    @Override public void onRequestPermissionsResult(int request,String[] perms,int[] grants){
        super.onRequestPermissionsResult(request,perms,grants);
        if(request!=1)return;
        if(grants.length>=2&&grants[0]==0&&grants[1]==0)choose();
        else status.setText("Allow Nearby devices to scan.");
    }
    private void choose(){
        if(choosingAutomatic){
            String saved=EcgService.enabled(this)?EcgService.saved(this):EcgService.workoutStrap(this);
            if(saved!=null){begin(saved);return;}
        }
        discover();
    }
    private final Runnable timeout=()->{
        endScan();
        if(found.isEmpty())status.setText("No Polar H10 found. Check strap contact and try again.");
    };
    private void endScan(){
        main.removeCallbacks(timeout);
        if(scan!=null)try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
        scan=null;
        if(history!=null)history.setVisibility(View.VISIBLE);
    }
    private void discover(){
        if(EcgService.state.active())return;
        reset(false);
        found.clear();
        status.setText("Looking for a Polar H10…");
        try{
            scanner=getSystemService(BluetoothManager.class).getAdapter().getBluetoothLeScanner();
            if(scanner==null){status.setText("Turn on Bluetooth to scan.");return;}
            scan=new ScanCallback(){
                @Override public void onScanFailed(int code){
                    if(this==scan){endScan();status.setText("Scan failed. Try again in a moment.");}
                }
                @Override public void onScanResult(int type,ScanResult result){
                    if(this!=scan)return;
                    try{
                        String name=result.getScanRecord()==null?null:result.getScanRecord().getDeviceName();
                        if(name==null)name=result.getDevice().getName();
                        if(!PolarH10.matches(name))return;
                        String address=result.getDevice().getAddress();
                        if(!found.add(address))return;
                        status.setText(choosingAutomatic?"Choose your automatic strap":"Choose your strap to start recording");
                        choices.setVisibility(View.VISIBLE);
                        ui.row(choices,R.drawable.ic_health,ACCENT,name,
                            choosingAutomatic?"Use for automatic ECG":"Start ECG recording",v->begin(address));
                    }catch(SecurityException e){endScan();status.setText("Bluetooth permission lost");}
                }
            };
            scanner.startScan(scan);
            history.setVisibility(View.GONE);
            main.postDelayed(timeout,15000);
        }catch(RuntimeException e){endScan();status.setText("Check Bluetooth and Nearby devices access.");}
    }
    private void begin(String address){
        endScan();
        choices.setVisibility(View.GONE);
        try{
            var intent=new Intent(this,EcgService.class).putExtra("device",address);
            if(choosingAutomatic)intent.setAction(EcgService.AUTO);
            startForegroundService(intent);
            status.setText("Starting session…");
        }catch(RuntimeException e){status.setText("Unable to start recording. Check permissions.");}
    }
    private static String duration(long seconds){
        return String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60);
    }
    private void show(EcgRecording.Window w){
        trace.window=w;trace.invalidate();
        trace.setVisibility(w==null?View.GONE:View.VISIBLE);
        stats.setVisibility(w==null?View.GONE:View.VISIBLE);
        if(w==null)return;
        if(w.hz()==0){
            trace.setVisibility(View.GONE);
            stats.setText(w.source()+" · "+w.intervals()+" RR intervals");
            return;
        }
        String time=String.format(Locale.getDefault(),"%tT",w.receivedMs());
        stats.setText(w.source()+" · "+w.hz()+" Hz · Auto scale\n"+duration(w.samples()/w.hz())+
            " captured · "+w.gaps()+" gaps · "+w.intervals()+" RR intervals\n"+(selected==null?"Latest packet ":"Strip starts near ")+time);
    }
    private void review(File file,int second){
        selected=file;
        int request=++revision;
        status.setText("Opening recording…");
        show(null);
        delete.setVisibility(View.VISIBLE);
        disk.execute(()->{
            try{
                var w=EcgRecording.read(file,second);
                main.post(()->{
                    if(revision!=request)return;
                    if(w.hz()==0){
                        status.setText(w.finished()?"Workout RR intervals":"Open or interrupted RR recording");
                        seek.setVisibility(View.GONE);
                        show(w);
                        return;
                    }
                    status.setText((w.finished()?"Replay":"Interrupted recording")+" · "+duration(second));
                    seek.setMax((int)Math.max(0,(w.samples()-1)/w.hz()));
                    seek.setProgress(second);
                    seek.setVisibility(seek.getMax()>0?View.VISIBLE:View.GONE);
                    show(w);
                });
            }catch(IOException e){
                main.post(()->{
                    if(revision!=request)return;
                    show(null);seek.setVisibility(View.GONE);status.setText("Could not read recording");
                });
            }
        });
    }
    private void confirmDelete(){
        File file=selected;
        new AlertDialog.Builder(this).setTitle("Delete this recording?")
            .setMessage("This permanently removes the recording from this phone.")
            .setNegativeButton("Cancel",null).setPositiveButton("Delete",(dialog,which)->{
                if(file==null||file!=selected)return;
                if(file.delete()){reset(EcgService.state.active());status.setText("Recording deleted");}
                else status.setText("Could not delete recording");
            }).show();
    }
    private final class Trace extends View {
        EcgRecording.Window window;
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path=new Path();
        Trace(){super(EcgActivity.this);setContentDescription("ECG waveform, up to four seconds");}
        @Override protected void onDraw(Canvas canvas){
            if(window==null||window.microvolts().length<2)return;
            int[] values=window.microvolts();
            int low=values[0],high=low;
            for(int v:values){low=Math.min(low,v);high=Math.max(high,v);}
            float w=getWidth(),h=getHeight();
            paint.setColor(LINE);paint.setStrokeWidth(1);
            for(int i=1;i<4;i++)canvas.drawLine(i*w/4,0,i*w/4,h,paint);
            canvas.drawLine(0,h/2,w,h/2,paint);
            float mid=(low+(float)high)/2,scale=h*.8f/Math.max(500,high-(float)low);
            path.rewind();
            for(int i=0;i<values.length;i++){
                float x=i*w/(4*window.hz()-1),y=h/2-(values[i]-mid)*scale;
                if(i==0)path.moveTo(x,y);else path.lineTo(x,y);
            }
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(ui.dp(2));paint.setColor(INK);
            canvas.drawPath(path,paint);
        }
    }
}
