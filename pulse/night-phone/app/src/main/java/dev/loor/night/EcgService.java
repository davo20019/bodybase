package dev.loor.night;

import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.BluetoothManager;
import android.content.*;
import android.os.*;
import java.io.*;

/** Phone-only manual sessions or opt-in contact detection for one selected strap. */
public final class EcgService extends Service implements EcgSource.Listener {
    private static final int ID=8642;
    static final String STOP="stop", AUTO="automatic";
    record State(boolean active,boolean automatic,boolean recording,String message,EcgRecording.Window window){}
    static volatile State state=new State(false,false,false,"Ready to scan",null);
    static File folder(Context c){return new File(c.getNoBackupFilesDir(),"chest-ecg");}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("chest-ecg",MODE_PRIVATE);}
    static boolean enabled(Context c){return prefs(c).contains("strap");}
    static String saved(Context c){return prefs(c).getString("strap",null);}
    static void disable(Context c){prefs(c).edit().remove("strap").apply();}
    static String workoutStrap(Context c){
        var saved=c.getSharedPreferences("gym-pulse",MODE_PRIVATE);
        return PolarH10.matches(saved.getString("name",null))?saved.getString("address",null):null;
    }
    static void restore(Context c){
        if(state.active()||!enabled(c)||!MeterService.allowed(c))return;
        try{
            if(!PhoneHost.paused(c)&&!GuestMode.get(c).state().active())
                c.startForegroundService(new Intent(c,EcgService.class).setAction(AUTO));
        }catch(RuntimeException ignored){/* Retry when the app opens. */}
    }
    private final HandlerThread thread=new HandlerThread("Chest ECG");
    private Handler worker;
    private EcgSource source;
    private EcgRecording recording;
    private H10Wear wear;
    private boolean stopping,automatic;
    private String address;
    private Notification.Builder notice;
    private String lastNotice;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable noSignal=()->{
        if(recording==null)finish("No signal. Check strap contact and try again.");
    };
    private final Runnable checkWear=new Runnable(){
        @Override public void run(){
            if(stopping||recording==null)return;
            if(!allowed()){finish("Session stopped after a mode change");return;}
            long now=SystemClock.elapsedRealtime();
            if(wear.shouldSave(now)){saveAndWait();return;}
            if(!wear.worn(now)&&state.window()!=null)gap("Contact lost · waiting before saving");
            worker.postDelayed(this,1000);
        }
    };
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onCreate(){
        super.onCreate();
        thread.start();
        worker=new Handler(thread.getLooper());
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&STOP.equals(intent.getAction())){
            disable(this);
            worker.post(()->finish("Stopped"));
            return START_NOT_STICKY;
        }
        if(state.active())return automatic?START_STICKY:START_NOT_STICKY;
        automatic=intent==null||AUTO.equals(intent.getAction());
        address=intent==null?null:intent.getStringExtra("device");
        if(automatic&&address==null)address=saved(this);
        if(address==null||!MeterService.allowed(this)||!allowed()){
            stopSelf();
            return START_NOT_STICKY;
        }
        try{
            var nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("chest_ecg","Chest ECG",NotificationManager.IMPORTANCE_LOW));
            var open=PendingIntent.getActivity(this,0,new Intent(this,EcgActivity.class),PendingIntent.FLAG_IMMUTABLE);
            var stop=PendingIntent.getService(this,0,new Intent(this,EcgService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
            notice=new Notification.Builder(this,"chest_ecg")
                .setSmallIcon(R.drawable.ic_health).setContentTitle(automatic?"Automatic chest ECG":"Chest ECG session")
                .setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null,automatic?"Turn off":"Stop",stop).build());
            lastNotice=automatic?"Waiting for Polar H10…":"Connecting…";
            startForeground(ID,notice.setContentText(lastNotice).build());
            if(automatic)prefs(this).edit().putString("strap",address).apply();
            state=new State(true,automatic,false,lastNotice,null);
            worker.post(this::begin);
        }catch(RuntimeException denied){
            state=new State(false,false,false,"Cannot start. Check Bluetooth permissions.",null);
            stopSelf();
            return START_NOT_STICKY;
        }
        return automatic?START_STICKY:START_NOT_STICKY;
    }
    @SuppressLint("MissingPermission")
    private void begin(){
        if(stopping)return;
        try{
            if(!allowed()){finish("Recording unavailable in this mode");return;}
            var device=getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(address);
            source=new H10Link(getApplicationContext(),worker,device,this,automatic);
            if(automatic)wear=new H10Wear();
            else worker.postDelayed(noSignal,60000);
            source.connect();
        }catch(RuntimeException e){finish("Cannot connect to this strap");}
    }
    private boolean allowed(){
        return !PhoneHost.paused(this)&&!GuestMode.get(this).state().active();
    }
    private void publish(String message,EcgRecording.Window window){
        state=new State(true,automatic,recording!=null,message,window);
        if(message.equals(lastNotice))return;
        lastNotice=message;
        try{getSystemService(NotificationManager.class).notify(ID,notice.setContentText(message).build());}
        catch(RuntimeException ignored){}
    }
    private void gap(String message){
        if(recording!=null)recording.disconnected();
        publish(message,null);
    }
    @Override public void status(String message){
        if(stopping)return;
        if(automatic)wear.disconnected();
        gap(message);
    }
    @Override public boolean contact(H10Wear.Contact contact){
        if(stopping)return false;
        long now=SystemClock.elapsedRealtime();
        if(wear.shouldSave(now)){saveAndWait();return false;}
        wear.update(contact,now);
        if(!wear.worn(now)){
            if(recording!=null)gap("Contact lost · waiting before saving");
            else if(contact==H10Wear.Contact.UNKNOWN)publish("No contact status · try manual recording",null);
            else publish("Waiting for strap contact…",null);
            return false;
        }
        if(recording==null)publish("Contact detected · starting ECG…",null);
        return true;
    }
    @Override public void intervals(int[] ticks){
        if(stopping||recording==null||ticks.length==0)return;
        if(!allowed()){finish("Session stopped after a mode change");return;}
        try{recording.intervals(ticks,System.currentTimeMillis());}
        catch(IOException e){finish("Recording stopped. Check phone storage.");}
    }
    @Override public void frame(EcgRecording.Frame frame){
        if(stopping)return;
        try{
            if(!allowed()){finish("Session stopped after a mode change");return;}
            long elapsed=SystemClock.elapsedRealtime();
            if(automatic){
                if(wear.shouldSave(elapsed)){saveAndWait();return;}
                if(!wear.worn(elapsed))return;
            }
            long now=System.currentTimeMillis();
            if(recording==null){
                File dir=folder(this);
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                recording=new EcgRecording(new File(dir,now+".ecg"),source.model(),source.sampleRate(),now);
                worker.removeCallbacks(noSignal);
                if(automatic)worker.postDelayed(checkWear,1000);
            }
            recording.append(frame,now);
            if(automatic)wear.savedFrame(elapsed);
            publish("Recording",recording.live());
        }catch(IOException|RuntimeException e){finish("Recording stopped. Check phone storage.");}
    }
    @Override public void failed(String message){finish(message);}
    private boolean closeSession(){
        worker.removeCallbacks(checkWear);
        worker.removeCallbacks(noSignal);
        if(source!=null){source.close();source=null;}
        if(recording!=null){
            try{recording.close();}catch(IOException e){return false;}
            finally{recording=null;}
        }
        return true;
    }
    private void saveAndWait(){
        if(!closeSession()){finish("Recording interrupted. Check storage.");return;}
        publish("Saved · waiting for Polar H10…",null);
        // Allow the previous PMD stop write to complete before opening another link.
        worker.postDelayed(this::begin,1500);
    }
    private void finish(String message){
        if(stopping)return;
        stopping=true;
        if(!closeSession())message="Recording interrupted. Check storage.";
        var ended=new State(false,false,false,message,null);
        main.post(()->{
            state=ended;
            stopSelf();
        });
    }
    @Override public void onDestroy(){
        worker.post(()->{
            finish("Session ended");
            worker.postDelayed(thread::quitSafely,1000);
        });
        super.onDestroy();
    }
}
