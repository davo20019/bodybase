package dev.loor.night;

import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** A single user-started recording. Only the data CCCD is written, never a machine control. */
@SuppressLint("MissingPermission")
public final class GymService extends Service {
    static volatile boolean active;
    static volatile String message="",metrics="";
    static volatile long started;
    static final String FINISH="finish";
    private final Handler main=new Handler(Looper.getMainLooper());
    private GymStore.Machine machine;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic data;
    private FitnessData parser;
    private long opened,wall,moving;
    private boolean closed;
    private GymLog log;
    private final AtomicBoolean failed=new AtomicBoolean();

    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null||FINISH.equals(intent.getAction())){
            finish("No movement recorded");return START_NOT_STICKY;
        }
        if(active||closed)return START_NOT_STICKY;
        machine=new GymStore.Machine(intent.getStringExtra("address"),intent.getStringExtra("name"),
            intent.getStringExtra("kind"),intent.getIntExtra("mode",FitnessData.TWO_DAYS),0);
        if(!MeterService.allowed(this)||machine.kind()==null||!FitnessData.DATA.containsKey(machine.kind())){
            stopSelf();return START_NOT_STICKY;
        }
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("gym","Gym workouts",NotificationManager.IMPORTANCE_LOW));
        var open=PendingIntent.getActivity(this,8490,new Intent(this,DevicesActivity.class),PendingIntent.FLAG_IMMUTABLE);
        var stop=PendingIntent.getService(this,8491,new Intent(this,GymService.class).setAction(FINISH),PendingIntent.FLAG_IMMUTABLE);
        startForeground(8490,new Notification.Builder(this,"gym").setSmallIcon(R.drawable.ic_health)
            .setVisibility(Notification.VISIBILITY_SECRET).setContentTitle("BodyReadout · Gym workout")
            .setContentText("Listening for movement").setContentIntent(open).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Finish workout",stop).build()).build());
        active=true;metrics="";started=0;
        wall=System.currentTimeMillis();opened=SystemClock.elapsedRealtime();
        connect();main.post(tick);
        return START_NOT_STICKY;
    }
    private final Runnable tick=new Runnable(){
        public void run(){
            if(closed)return;
            long now=SystemClock.elapsedRealtime();
            if(failed.get()){finish("Storage error");return;}
            if(started==0&&now-opened>120000){finish("No movement detected. Wake the machine and try again.");return;}
            if(now-opened>=GymLog.LIMIT||started>0&&now-moving>=("treadmill".equals(machine.kind())?120000:60000)){
                finish("Workout ended");return;
            }
            main.postDelayed(this,1000);
        }
    };
    private final Runnable timeout=this::retry;
    private void connect(){
        if(closed)return;
        message=started==0?"Connecting to "+machine.name():"Reconnecting…";
        try{
            var adapter=getSystemService(BluetoothManager.class).getAdapter();
            parser=new FitnessData(machine.kind());
            link=adapter.getRemoteDevice(machine.address()).connectGatt(this,false,callbacks,
                BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,main);
            if(link==null)throw new IllegalStateException();
            arm();
        }catch(RuntimeException e){retry();}
    }
    private void arm(){main.removeCallbacks(timeout);main.postDelayed(timeout,20000);}
    private void disconnect(){
        main.removeCallbacks(timeout);
        var old=link;link=null;data=null;
        if(old!=null){
            try{old.disconnect();}catch(RuntimeException ignored){}
            try{old.close();}catch(RuntimeException ignored){}
        }
    }
    private void retry(){
        if(closed)return;
        disconnect();message="Connection lost · retrying";
        main.postDelayed(this::connect,3500);
    }
    private final BluetoothGattCallback callbacks=new BluetoothGattCallback(){
        @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
            if(g!=link)return;
            if(status!=0||next==BluetoothProfile.STATE_DISCONNECTED){retry();return;}
            try{if(next==BluetoothProfile.STATE_CONNECTED&&!g.discoverServices())retry();}
            catch(RuntimeException e){retry();}
        }
        @Override @SuppressWarnings("deprecation") public void onServicesDiscovered(BluetoothGatt g,int status){
            if(g!=link)return;
            if(status!=0){retry();return;}
            try{
                var service=g.getService(FitnessData.SERVICE);
                data=service==null?null:service.getCharacteristic(FitnessData.DATA.get(machine.kind()));
                if(data==null||(data.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)==0){
                    finish("This machine does not share compatible workout data.");return;
                }
                var cccd=data.getDescriptor(FitnessData.id("2902"));
                byte[] value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
                if(cccd==null||!g.setCharacteristicNotification(data,true))throw new IllegalStateException();
                boolean ok=Build.VERSION.SDK_INT>=33?g.writeDescriptor(cccd,value)==BluetoothStatusCodes.SUCCESS:
                    cccd.setValue(value)&&g.writeDescriptor(cccd);
                if(!ok)retry();
            }catch(RuntimeException e){retry();}
        }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
            if(g!=link||d.getCharacteristic()!=data)return;
            if(status!=0){retry();return;}
            message="Connected · start moving";arm();
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
            receive(g,ch,bytes);
        }
        @Override @SuppressWarnings("deprecation") public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch){
            if(Build.VERSION.SDK_INT<33)receive(g,ch,ch.getValue());
        }
    };
    private void receive(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
        if(g!=link||ch!=data||closed)return;
        long now=SystemClock.elapsedRealtime();
        var s=parser.feed(bytes,now);
        if(s==null)return;
        arm();
        if(s.moving(machine.kind())){
            if(started==0)started=now;
            moving=now;message="Recording · "+machine.name();
        }else message=started>0?"Paused · resume moving or finish":"Connected · start moving";
        metrics=s.metrics(machine.kind());
        if(started==0)return;
        long stamp=wall+(now-opened);
        GymStore.disk.execute(()->{
            if(failed.get())return;
            try{
                if(log==null)log=new GymLog(GymStore.dir(this),machine.kind());
                log.append(stamp,s);
            }catch(IOException e){failed.set(true);}
        });
    }
    private void finish(String reason){
        if(closed)return;
        closed=true;main.removeCallbacksAndMessages(null);disconnect();
        message=started>0?"Saving workout…":reason;
        var app=getApplicationContext();
        GymStore.disk.execute(()->{
            try{
                if(log!=null&&log.finish()){
                    if(!failed.get())GymStore.remember(app,machine,System.currentTimeMillis());
                    message=failed.get()?"Storage full · partial workout saved":"Workout saved";
                    PressureSync.retry(app);
                }else if(failed.get())message="Workout could not be saved. Check free storage.";
            }catch(IOException e){message="Save interrupted. Free storage and reopen BodyReadout.";}
            finally{main.post(()->{active=false;metrics="";started=0;stopSelf();});}
        });
    }
    @Override public void onDestroy(){if(!closed&&active)finish("Workout interrupted");super.onDestroy();}
}
