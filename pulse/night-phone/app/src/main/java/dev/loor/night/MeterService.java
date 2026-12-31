package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import java.time.ZoneId;
import java.util.*;

/** A screen-off filtered scan initiates direct connections only to the selected bond. */
@SuppressLint("MissingPermission")
public final class MeterService extends Service {
    static final DeviceProfile DEVICE=DeviceProfile.get("glucose_meter");
    static final UUID GLS=DEVICE.service(),MEASUREMENT=DEVICE.data(),CONTEXT=id("2a34"),RACP=id("2a52"),CCCD=id("2902");
    private static UUID id(String n){return UUID.fromString("0000"+n+"-0000-1000-8000-00805f9b34fb");}
    static volatile String state="";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("guide",MODE_PRIVATE);}
    static boolean allowed(Context c){return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
        &&c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)==PackageManager.PERMISSION_GRANTED;}
    private boolean allowed(){return allowed(this);}
    static void restore(Context c){
        if(prefs(c).getBoolean("enabled",false)&&state.isEmpty()&&allowed(c)){
            try{c.startForegroundService(new Intent(c,MeterService.class));}
            catch(RuntimeException e){prefs(c).edit().putString("issue","Open Accu-Chek Guide to resume").apply();}
        }
    }
    private final Handler main=new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothDevice device;
    private BluetoothGatt link;
    private BluetoothLeScanner scanner;
    private long cooldown;
    private final ScanCallback scan=new ScanCallback(){
        @Override public void onScanResult(int type,ScanResult r){
            if(scanner!=null&&device.equals(r.getDevice())&&r.isConnectable()&&SystemClock.elapsedRealtime()>=cooldown)connect(r.getDevice());
        }
        @Override public void onScanFailed(int error){
            scanner=null;
            if(!stopped){state="Restarting Bluetooth scan";main.postDelayed(listenAgain,31000);}
        }
    };
    private final Runnable listenAgain=this::listen;
    private void stopScan(){
        main.removeCallbacks(listenAgain);
        if(scanner!=null)try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
        scanner=null;
    }
    private void listen(){
        if(stopped||scanner!=null||!allowed()||!adapter.isEnabled())return;
        try{
            scanner=adapter.getBluetoothLeScanner();
            var filter=new ScanFilter.Builder().setDeviceAddress(device.getAddress()).build();
            var settings=new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build();
            scanner.startScan(Collections.singletonList(filter),settings,scan);
            if(link==null)state="Listening for your meter";
        }catch(RuntimeException e){scan.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);}
    }
    private BluetoothGattCharacteristic measurement,context,racp;
    private BluetoothGattDescriptor waiting;
    private PowerManager.WakeLock wake;
    private MeterBatch batch;
    private boolean stopped,saving;

    private final Runnable timeout=()->fail("Transfer interrupted · waiting to retry");
    private void arm(){main.removeCallbacks(timeout);main.postDelayed(timeout,30000);}
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();
        adapter=getSystemService(BluetoothManager.class).getAdapter();
        IntentFilter filter=new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,RECEIVER_EXPORTED);
        else registerReceiver(changes,filter);
    }
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(!allowed()||adapter==null||!prefs(this).getBoolean("enabled",false)){
            stopSelf();return START_NOT_STICKY;
        }
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("guide","Meter connection",NotificationManager.IMPORTANCE_LOW));
        var open=PendingIntent.getActivity(this,72,new Intent(this,MeterActivity.class),PendingIntent.FLAG_IMMUTABLE);
        startForeground(72,new Notification.Builder(this,"guide").setSmallIcon(R.drawable.ic_glucose)
            .setVisibility(Notification.VISIBILITY_SECRET).setContentTitle("BodyReadout")
            .setContentText("Listening for Accu-Chek Guide").setOngoing(true).setContentIntent(open).build());
        if(device==null){
            try{
                device=adapter.getRemoteDevice(prefs(this).getString("address",""));
                beginListening();
            }catch(RuntimeException e){pause();}
        }
        return START_STICKY;
    }
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            if(device==null||stopped)return;
            if(!allowed()){pause();return;}
            if(!adapter.isEnabled()){stopScan();close();state="Waiting for Bluetooth";return;}
            if(BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())&&
                    !device.equals(intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)))return;
            beginListening();
        }
    };
    private void beginListening(){
        if(!adapter.isEnabled()){state="Waiting for Bluetooth";return;}
        if(device.getBondState()!=BluetoothDevice.BOND_BONDED){pause();return;}
        listen();
        // A meter that Android just paired may still be connected and no longer advertising.
        for(var peer:getSystemService(BluetoothManager.class).getConnectedDevices(BluetoothProfile.GATT)){
            if(device.equals(peer))connect(peer);
        }
    }
    private void connect(BluetoothDevice peer){
        if(stopped||link!=null||saving||!device.equals(peer))return;

        if(!allowed()){pause();return;}
        if(!adapter.isEnabled()){state="Waiting for Bluetooth";return;}
        if(device.getBondState()!=BluetoothDevice.BOND_BONDED){pause();return;}
        state="Connecting to meter";
        try{
            link=peer.connectGatt(this,false,callbacks,BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,main);
            arm();
            if(link==null)throw new IllegalStateException();
        }catch(RuntimeException e){fail("Bluetooth unavailable · retrying");}
    }
    private boolean current(BluetoothGatt g){
        return !stopped&&g==link&&allowed()&&device.equals(g.getDevice())&&device.getBondState()==BluetoothDevice.BOND_BONDED;
    }
    private void close(){
        main.removeCallbacks(timeout);
        BluetoothGatt old=link;link=null;measurement=context=racp=null;waiting=null;batch=null;
        if(old!=null){
            try{old.disconnect();}catch(RuntimeException ignored){}
            try{old.close();}catch(RuntimeException ignored){}
        }
        if(wake!=null&&wake.isHeld())wake.release();
        wake=null;
    }
    private void fail(String issue){
        close();
        if(stopped)return;
        prefs(this).edit().putString("issue",issue).apply();
        state="Waiting for the next connection";
        cooldown=SystemClock.elapsedRealtime()+2500;
    }
    private void pause(){
        stopped=true;stopScan();close();
        prefs(this).edit().putBoolean("enabled",false).putString("issue","Check Nearby devices and pair in Bluetooth settings").apply();
        stopSelf();
    }
    @Override public void onDestroy(){
        stopped=true;stopScan();close();state="";
        unregisterReceiver(changes);super.onDestroy();
    }
    private final BluetoothGattCallback callbacks=new BluetoothGattCallback(){
        @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
            if(g!=link)return;
            if(!current(g)||status!=0||next==BluetoothProfile.STATE_DISCONNECTED){fail("Disconnected · will retry");return;}
            if(next!=BluetoothProfile.STATE_CONNECTED)return;
            state="Checking meter";
            wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BodyReadout:Guide");
            wake.setReferenceCounted(false);wake.acquire(120000);
            arm();
            try{if(!g.discoverServices())fail("Could not check meter");}
            catch(RuntimeException e){fail("Bluetooth unavailable");}
        }
        @Override public void onServicesDiscovered(BluetoothGatt g,int status){
            if(!current(g))return;
            BluetoothGattService service=g.getService(GLS);
            if(status!=0||service==null){fail("Glucose service unavailable · check selected meter");return;}
            measurement=service.getCharacteristic(MEASUREMENT);
            context=service.getCharacteristic(CONTEXT);
            racp=service.getCharacteristic(RACP);
            if(measurement==null||racp==null){fail("Meter lacks the glucose profile");return;}
            subscribe(g,measurement);
        }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
            if(!current(g)||waiting==null||d!=waiting)return;
            waiting=null;
            if(status!=0){fail("Subscription failed · check pairing");return;}
            var ch=d.getCharacteristic();
            if(ch==measurement&&context!=null)subscribe(g,context);
            else if(ch==measurement||ch==context)subscribe(g,racp);
            else if(ch==racp)request(g);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic ch,int status){
            if(current(g)&&ch==racp&&status!=0)fail("Meter declined the read request");
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
            receive(g,ch,bytes);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch){
            if(Build.VERSION.SDK_INT<33)receive(g,ch,ch.getValue());
        }
    };

    // Only CCCD enablement and RACP Report Stored Records (opcode 1).
    @SuppressWarnings("deprecation")
    private void subscribe(BluetoothGatt g,BluetoothGattCharacteristic ch){
        if(!current(g)||!GLS.equals(ch.getService().getUuid())||
           !(ch==measurement||ch==context||ch==racp))return;
        try{
            waiting=ch.getDescriptor(CCCD);
            byte[] value=ch==racp?BluetoothGattDescriptor.ENABLE_INDICATION_VALUE:BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
            if(waiting==null||!g.setCharacteristicNotification(ch,true))throw new IllegalStateException();
            arm();
            boolean ok=Build.VERSION.SDK_INT>=33?g.writeDescriptor(waiting,value)==BluetoothStatusCodes.SUCCESS:
                waiting.setValue(value)&&g.writeDescriptor(waiting);
            if(!ok)throw new IllegalStateException();
        }catch(RuntimeException e){fail("Could not subscribe to meter");}
    }
    @SuppressWarnings("deprecation")
    private void request(BluetoothGatt g){
        if(!current(g)||!RACP.equals(racp.getUuid())||!GLS.equals(racp.getService().getUuid()))return;
        try{
            batch=new MeterBatch(MeterStore.get(this).last(device.getAddress()),ZoneId.systemDefault());
            byte[] cmd=batch.request();
            int type=BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
            state="Reading new tests";arm();
            boolean sent;
            if(Build.VERSION.SDK_INT>=33)sent=g.writeCharacteristic(racp,cmd,type)==BluetoothStatusCodes.SUCCESS;
            else{racp.setWriteType(type);sent=racp.setValue(cmd)&&g.writeCharacteristic(racp);}
            if(!sent)throw new IllegalStateException();
        }catch(RuntimeException e){fail("Could not request readings");}
    }
    private void receive(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] value){
        if(!current(g)||batch==null)return;
        arm();
        try{
            if(ch==measurement)batch.measurement(value);
            else if(ch==context)batch.context(value);
            else if(ch==racp)complete(batch.finish(value));
        }catch(RuntimeException e){fail("Incomplete transfer · will retry");}
    }
    private void complete(MeterBatch.Result result){
        String address=device.getAddress();
        saving=true;state="Saving on phone";
        main.removeCallbacks(timeout);
        // Ignore a disconnect after the terminal indication while committing the inbox.
        BluetoothGatt old=link;link=null;batch=null;
        try{old.disconnect();}catch(RuntimeException ignored){}
        try{old.close();}catch(RuntimeException ignored){}
        MeterStore.worker.execute(()->{
            try{
                MeterStore.get(this).save(address,result);
                var update=prefs(this).edit().remove("issue").putLong("checked",System.currentTimeMillis());
                if(!result.entries().isEmpty()||result.skipped()!=0)update.putInt("skipped",result.skipped());
                update.apply();
                PressureSync.retry(this);
                if(result.entries().stream().anyMatch(e->e.timing()==Glucose.Timing.UNSURE))MealPrompt.refresh(this);
            }catch(RuntimeException e){prefs(this).edit().putString("issue","Check phone storage and retry").apply();}
            finally{main.post(()->{
                saving=false;close();
                if(!stopped){state="Listening for your meter";cooldown=SystemClock.elapsedRealtime()+10000;}
            });}
        });
    }
}
