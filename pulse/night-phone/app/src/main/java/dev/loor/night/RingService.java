package dev.loor.night;

import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Optional phone-only listener. The notification never contains sensor readings. */
@SuppressLint("MissingPermission")
public final class RingService extends Service {
    private static final int ID=8541;
    private static final String STOP="dev.loor.night.STOP_RING";
    private static volatile RingService active;
    static volatile int revision;
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("pulse-oximeter",MODE_PRIVATE);}
    static boolean enabled(Context c){return PhoneHost.LOCAL&&prefs(c).getBoolean("autoSync",false);}
    static boolean selected(Context c){
        var p=prefs(c);
        return PulseOximeter.WELLUE.label.equals(p.getString("profile",""))
            &&BluetoothAdapter.checkBluetoothAddress(p.getString("address",null));
    }
    static boolean restore(Context c){
        if(!enabled(c)||!selected(c)||!MeterService.allowed(c)||PhoneHost.paused(c))return false;
        if(active!=null)return true;
        try{c.startForegroundService(new Intent(c,RingService.class));return true;}
        catch(RuntimeException unavailable){return false;}
    }
    static void disable(Context c){
        prefs(c).edit().remove("autoSync").apply();
        var service=active;
        if(service!=null&&service.window!=null)service.window.disconnect();
        c.stopService(new Intent(c,RingService.class));
    }
    /** The newest value while the ring is on, for the large readout. */
    static PulseOximeter.Reading reading(){
        RingService s=active;
        return s==null||s.window==null?null:s.window.display(SystemClock.elapsedRealtime());
    }
    static String display(){
        RingService s=active;
        if(s==null)return "Automatic sync paused. Reopen this screen.";
        var value=s.window==null?null:s.window.display(SystemClock.elapsedRealtime());
        if(value!=null)return OximeterActivity.format(value);
        return s.message;
    }

    // One writer for manual and background sessions. Never hold the live window
    // or stall Bluetooth while the history lock is busy with a phone backup.
    private static final ThreadPoolExecutor writer=new ThreadPoolExecutor(0,1,30,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(120),r->new Thread(r,"ring-history-writer"),new ThreadPoolExecutor.CallerRunsPolicy());
    static volatile long lastSaved;
    private static volatile long lastCommit=-1;
    static volatile boolean saveFailed;
    static void receive(Context c,LiveOximeter session,RingSync.Sample sample,boolean ring,long now){
        var point=session.sample(sample,ring,System.currentTimeMillis(),now);
        if(point==null||!PhoneHost.LOCAL)return;
        Context app=c.getApplicationContext();
        writer.execute(()->{
            try{
                PhoneHost.call(app,"ring_sample",Long.toString(point.timestamp_ms()),
                    point.spo2_pct()==null?"":Integer.toString(point.spo2_pct().intValue()),
                    point.pulse_bpm()==null?"":Integer.toString(point.pulse_bpm().intValue()));
                lastSaved=point.timestamp_ms();
                lastCommit=SystemClock.elapsedRealtime();
                saveFailed=false;
            }catch(RuntimeException unavailable){
                saveFailed=true;
            }
        });
    }

    static void save(Context c,String stamp,byte[] data)throws Exception{
        byte[] record=new JSONObject().put("kind","o2ring-s-v1").put("name",stamp+".bin")
            .put("binary",Base64.getEncoder().encodeToString(data)).toString().getBytes(UTF_8);
        SyncDestination.active(c).connect(session->{
            if(!session.send(record))throw new IOException("Recording was not accepted");
        });
    }

    private final Handler main=new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private String address;
    private volatile String message="Waiting for your ring";
    private volatile LiveOximeter window;
    private Thread worker;
    private final Runnable retry=this::listen;
    private int failures;
    private volatile boolean transferring;
    // Diagnostics expose connection state only. No sensor values or identifiers.
    @Override protected void dump(java.io.FileDescriptor fd,java.io.PrintWriter out,String[] args){
        var sample=window==null?null:window.display(SystemClock.elapsedRealtime());
        boolean fresh=sample!=null;
        out.println("listening="+(active==this)+" scanning="+(scan!=null)+" session="+(worker!=null)
            +" fresh="+fresh+" liveOxygen="+(fresh&&sample.oxygen()>0)+" livePulse="+(fresh&&sample.pulse()>0)
            +" historySaved="+(lastCommit>=0&&SystemClock.elapsedRealtime()-lastCommit<LiveOximeter.FRESH_MS)+" historyError="+saveFailed
            +" transferring="+transferring+" saved="+revision+" retry="+(failures>0));
    }
    private final BroadcastReceiver bluetooth=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(active!=RingService.this||worker!=null)return;
            main.removeCallbacks(retry);
            stopScan();
            listen();
        }
    };
    @Override public void onCreate(){
        super.onCreate();
        var filter=new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(bluetooth,filter,RECEIVER_EXPORTED);
        else registerReceiver(bluetooth,filter);
    }
    private boolean current(){
        return active==this&&enabled(this)&&MeterService.allowed(this)&&!PhoneHost.paused(this)
            &&address.equals(prefs(this).getString("address",null))&&selected(this);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&STOP.equals(intent.getAction())){disable(this);return START_NOT_STICKY;}
        if(!enabled(this)||!selected(this)||!MeterService.allowed(this)||PhoneHost.paused(this)){
            stopSelf();return START_NOT_STICKY;
        }
        if(active==this)return START_STICKY;
        address=prefs(this).getString("address",null);
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("ring_sync","Ring sync",NotificationManager.IMPORTANCE_LOW));
        var open=PendingIntent.getActivity(this,ID,new Intent(this,OximeterActivity.class),PendingIntent.FLAG_IMMUTABLE);
        var stop=PendingIntent.getService(this,ID,new Intent(this,RingService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
        try{
            startForeground(ID,new Notification.Builder(this,"ring_sync")
                .setContentTitle("BodyReadout · Automatic ring sync")
                .setContentText("Tap for live readings and sync status")
                .setContentIntent(open).setSmallIcon(R.drawable.ic_oxygen)
                .setVisibility(Notification.VISIBILITY_SECRET).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"Turn off",stop).build()).build());
        }catch(SecurityException denied){stopSelf();return START_NOT_STICKY;}
        active=this;
        listen();
        return START_STICKY;
    }
    private void stopScan(){
        ScanCallback old=scan;scan=null;
        if(old!=null&&scanner!=null)try{scanner.stopScan(old);}catch(RuntimeException ignored){}
        scanner=null;
    }
    private void listen(){
        if(!current()){stopSelf();return;}
        if(scan!=null||worker!=null)return;
        if(window!=null)window.disconnect();
        try{
            var adapter=getSystemService(BluetoothManager.class).getAdapter();
            scanner=adapter==null?null:adapter.getBluetoothLeScanner();
            if(scanner==null){message="Waiting for Bluetooth";main.postDelayed(retry,30000);return;}
            window=LiveOximeter.begin();
            scan=new ScanCallback(){
                @Override public void onScanResult(int type,ScanResult item){
                    if(this!=scan||!current()||!item.isConnectable()||item.getScanRecord()==null
                        ||!address.equals(item.getDevice().getAddress()))return;
                    stopScan();
                    OximeterLink.track(window,RingService.this,item.getDevice());
                    worker=new Thread(()->follow(item),"ring-sync");
                    worker.start();
                }
                @Override public void onScanFailed(int error){
                    if(this==scan)restartScan();
                }
            };
            var filter=new ScanFilter.Builder().setDeviceAddress(address).build();
            var settings=new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build();
            scanner.startScan(Collections.singletonList(filter),settings,scan);
            if(message.equals("Waiting for Bluetooth"))message="Waiting for your ring";
        }catch(RuntimeException unavailable){restartScan();}
    }
    private void restartScan(){
        stopScan();
        if(window!=null)window.disconnect();
        message="Checking Bluetooth again shortly";
        main.postDelayed(retry,31000);
    }
    private void check()throws InterruptedException{
        if(Thread.currentThread().isInterrupted()||!current())throw new InterruptedException();
    }
    private void follow(ScanResult item){
        long delay=10000;
        message="Connecting to your ring…";
        try(var link=new OximeterLink();RingSession vendor=RingDriver.create(getApplication(),item,true)){
            check();
            if(vendor==null)link.open(this,item.getDevice(),PulseOximeter.WELLUE);
            RingSession ring=vendor==null?new O2Ring(link):vendor;
            ring.start();
            window.connected();
            message="Waiting for a live reading";
            var removal=new RingSync();
            boolean worn=false;
            while(true){
                check();
                RingSync.Sample sample;
                try{sample=ring.sample();}
                catch(IOException ended){
                    // Some firmware stops live replies when the recording closes.
                    // Ask for finished files, never infer a sample from silence.
                    break;
                }
                long now=SystemClock.elapsedRealtime();
                receive(this,window,sample,true,now);
                worn=sample.state()==RingSync.State.WORN;
                if(removal.ready(sample.state(),now))break;
                if(worn){
                    message="Waiting for a fresh reading";
                    failures=0;
                }else{
                    message=sample.state()==RingSync.State.OFF?"Waiting for the ring countdown":"Checking ring contact";
                }
                if(vendor==null)Thread.sleep(1000);
            }
            check();
            window.transfer();
            transferring=true;
            message="Looking for finished recordings…";
            var wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BodyReadout:RingSync");
            wake.acquire(180000);
            try{
                var result=RingSync.transfer(ring,text->message=text,(stamp,data)->{
                    check();
                    save(this,stamp,data);
                    revision++;
                });
                // An old file can download after a live timeout. That does not mean
                // the wearer removed the ring. Resume scanning promptly in that case.
                if(worn){
                    message="Checking for live readings again";
                    delay=10000;
                }else if(result.unfinished()>0||result.saved()==0){
                    message="Waiting for a finished recording · Will retry";
                    delay=30000;
                }else{
                    message="Sync complete · Waiting for your next recording";
                    delay=300000;
                    failures=0;
                }
            }finally{if(wake.isHeld())wake.release();}
        }catch(InterruptedException stopped){Thread.currentThread().interrupt();}
        catch(Exception|LinkageError unavailable){
            message="Waiting to retry · Wake your ring if it’s off";
            delay=Math.min(300000L,10000L<<Math.min(5,failures++));
        }finally{
            window.disconnect();
            transferring=false;
            long wait=delay;
            main.post(()->{
                worker=null;
                if(active!=this)return;
                if(current())main.postDelayed(retry,wait);
                else stopSelf();
            });
        }
    }
    @Override public void onDestroy(){
        unregisterReceiver(bluetooth);
        if(active==this)active=null;
        main.removeCallbacks(retry);
        stopScan();
        if(worker!=null)worker.interrupt();
        if(window!=null)window.disconnect();
        super.onDestroy();
    }
}
