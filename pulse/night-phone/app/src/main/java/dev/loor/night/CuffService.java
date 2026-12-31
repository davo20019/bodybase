package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import java.time.*;
import java.util.*;

/** One user-selected, bonded monitor. PressureSync handles storage and watch prompts. */
@SuppressLint("MissingPermission")
public final class CuffService extends Service {
    static final DeviceProfile DEVICE=DeviceProfile.get("ua_651");
    static final UUID BP=DEVICE.service(), MEASUREMENT=DEVICE.data();
    private static final UUID CLOCK=uuid("2a08"), CCCD=uuid("2902");
    private static UUID uuid(String n){return UUID.fromString("0000"+n+"-0000-1000-8000-00805f9b34fb");}
    static volatile String state="";
    private final Handler main=new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothDevice device;
    private BluetoothLeScanner scanner;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic measurement,clock,feature;
    private Integer features;
    private boolean intermediate;
    private boolean bypassFeatures;
    private final Runnable featureDeadline=()->{
        if(feature!=null && link!=null){
            // A timed-out Android read may still own the GATT queue. Bypass it on reconnect.
            feature=null; bypassFeatures=true;
            prepareClock(link);
        }
    };
    private BluetoothGattDescriptor subscription;
    private String selected;
    private ZoneId packetZone;
    private PowerManager.WakeLock wake;
    private long cooldown;
    private boolean pairing, stopped, clockPending;
    static SharedPreferences prefs(Context c){return PressureSync.prefs(c);}
    static boolean allowed(Context c){
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
            && c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)==PackageManager.PERMISSION_GRANTED;
    }
    static void start(Context context,String address){
        Intent i=new Intent(context,CuffService.class);
        if(address!=null)i.putExtra("selected",address);
        context.startForegroundService(i);
    }
    static void restore(Context c){
        PressureSync.retry(c);
        if(prefs(c).getBoolean("enabled",false)&&allowed(c)&&state.isEmpty()){
            try{start(c,null);}catch(RuntimeException e){prefs(c).edit().putString("issue","Open Blood pressure to resume").apply();}
        }
    }
    public static final class Restore extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent i){
            if(Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())||Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())){restore(c);MeterService.restore(c);ScaleService.restore(c);RingService.restore(c);}
        }
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();
        adapter=getSystemService(BluetoothManager.class).getAdapter();
        IntentFilter f=new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,f,RECEIVER_EXPORTED);
        else registerReceiver(changes,f);
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent!=null&&"pause".equals(intent.getAction())){pause("");return START_NOT_STICKY;}
        if(!allowed()||adapter==null){pause("Allow Nearby devices to connect");return START_NOT_STICKY;}
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("cuff","Cuff connection",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,4,new Intent(this,CuffActivity.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause=PendingIntent.getService(this,5,new Intent(this,CuffService.class).setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,"cuff").setSmallIcon(R.drawable.ic_health)
            .setVisibility(Notification.VISIBILITY_SECRET).setContentTitle("BodyReadout")
            .setContentText("Listening for your Bluetooth cuff").setOngoing(true).setContentIntent(open)
            .addAction(new Notification.Action.Builder(null,"Pause",pause).build()).build();
        startForeground(41,n);
        if(selected!=null&&!stopped)return START_STICKY;
        stopped=false;
        String choice=intent==null?null:intent.getStringExtra("selected");
        selected=choice!=null?choice:prefs(this).getString("address",null);
        if(!BluetoothAdapter.checkBluetoothAddress(selected)||(choice==null&&!prefs(this).getBoolean("enabled",false))){
            pause("Select a cuff first");return START_NOT_STICKY;
        }
        try{
            device=adapter.getRemoteDevice(selected);
            if(!adapter.isEnabled()){state="Waiting for Bluetooth";return START_STICKY;}
            if(bonded())ready(choice!=null);
            else if(choice!=null){
                pairing=true;state="Pairing · confirm on your phone";
                main.postDelayed(pairTimeout,65000);
                if(device.getBondState()!=BluetoothDevice.BOND_BONDING&&!device.createBond())pause("Pairing failed · try again in Pr mode");
            }else pause("Pair your cuff again");
        }catch(RuntimeException e){pause("Check Bluetooth and Nearby devices");}
        return START_STICKY;
    }

    private boolean allowed(){return allowed(this);}
    private boolean bonded(){
        return !stopped&&allowed()&&device!=null&&device.getBondState()==BluetoothDevice.BOND_BONDED;
    }
    private final Runnable pairTimeout=()->{
        if(pairing){
            if(bonded())ready(true);
            else pause("Pairing timed out · hold START until Pr");
        }
    };
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(stopped||device==null)return;
            if(!allowed()){pause("Allow Nearby devices");return;}
            if(BluetoothAdapter.ACTION_STATE_CHANGED.equals(i.getAction())){
                if(!adapter.isEnabled()){close();stopScan();state="Waiting for Bluetooth";}
                else if(bonded())ready(false);
                else if(!pairing)pause("Pair your cuff again");
                return;
            }
            if(!device.equals(i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)))return;
            if(bonded()&&pairing)ready(true);
            else if(device.getBondState()==BluetoothDevice.BOND_NONE)pause("Pair your cuff again in Pr mode");
        }
    };
    private void ready(boolean connectNow){
        if(!bonded())return;
        if(!selected.equals(prefs(this).getString("address",null))){
            prefs(this).edit().remove("clockSet").remove("zone").apply();
        }
        pairing=false;main.removeCallbacks(pairTimeout);
        prefs(this).edit().putString("address",selected).putBoolean("enabled",true).remove("issue").apply();
        listen();
        if(connectNow)connect();
    }
    private final Runnable retryScan=this::listen;
    private void listen(){
        if(!bonded()||scanner!=null||!adapter.isEnabled())return;
        try{
            scanner=adapter.getBluetoothLeScanner();
            if(scanner==null)throw new IllegalStateException();
            // A non-empty hardware filter keeps screen-off discovery scoped to this bond.
            ScanFilter filter=new ScanFilter.Builder().setDeviceAddress(selected).build();
            scanner.startScan(Collections.singletonList(filter),new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).setReportDelay(0).build(),scan);
            state="Waiting for the cuff";
        }catch(RuntimeException e){rescan();}
    }
    private void rescan(){
        stopScan();state="Bluetooth scan interrupted · retrying";
        main.removeCallbacks(retryScan);
        if(!stopped)main.postDelayed(retryScan,30000);
    }
    private final ScanCallback scan=new ScanCallback(){
        @Override public void onScanFailed(int code){if(!stopped)rescan();}
        @Override public void onScanResult(int type,ScanResult result){
            if(!stopped&&device.equals(result.getDevice())&&SystemClock.elapsedRealtime()>=cooldown)connect();
        }
    };
    private void stopScan(){
        if(scanner!=null)try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
        scanner=null;
    }
    private void connect(){
        if(link!=null||!bonded())return;
        try{
            state="Connecting to cuff";
            wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BodyReadout:Cuff");
            wake.setReferenceCounted(false);wake.acquire(90000);
            packetZone=ZoneId.of(prefs(this).getString("zone",ZoneId.systemDefault().getId()));
            link=device.connectGatt(this,false,gatt,BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,main);
            if(link==null){close();return;}
            arm(12000);
        }catch(RuntimeException e){close();}
    }
    private final Runnable deadline=this::close;
    private void arm(long ms){main.removeCallbacks(deadline);main.postDelayed(deadline,ms);}
    private void close(){
        main.removeCallbacks(deadline);
        BluetoothGatt old=link;link=null;clockPending=false;
        main.removeCallbacks(featureDeadline);
        measurement=null;clock=null;subscription=null;feature=null;features=null;intermediate=false;
        cooldown=SystemClock.elapsedRealtime()+900;
        if(old!=null){
            try{old.disconnect();}catch(RuntimeException ignored){}
            try{old.close();}catch(RuntimeException ignored){}
        }
        if(wake!=null&&wake.isHeld())wake.release();
        wake=null;
        if(!stopped)state="Waiting for the cuff";
    }
    private void pause(String reason){
        stopped=true;pairing=false;
        prefs(this).edit().putBoolean("enabled",false).putString("issue",reason).apply();
        main.removeCallbacksAndMessages(null);stopScan();close();state="";
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){
        stopped=true;main.removeCallbacksAndMessages(null);
        unregisterReceiver(changes);stopScan();close();state="";
        super.onDestroy();
    }
    private boolean current(BluetoothGatt g){
        return g==link&&bonded()&&device.equals(g.getDevice());
    }
    private boolean accepts(BluetoothGattCharacteristic ch){
        return ch!=null&&MEASUREMENT.equals(ch.getUuid())&&ch.getService()!=null&&BP.equals(ch.getService().getUuid());
    }

    private final BluetoothGattCallback gatt=new BluetoothGattCallback(){
        @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
            if(g!=link)return;
            if(status!=BluetoothGatt.GATT_SUCCESS||next==BluetoothProfile.STATE_DISCONNECTED||!current(g)){close();return;}
            if(next==BluetoothProfile.STATE_CONNECTED){
                state="Connected · checking cuff";
                if(!g.discoverServices())close();
                else arm(12000);
            }
        }
        @Override public void onServicesDiscovered(BluetoothGatt g,int status){
            if(!current(g))return;
            BluetoothGattService bp=g.getService(BP);
            if(status!=0||bp==null){close();return;}
            measurement=bp.getCharacteristic(MEASUREMENT);
            if(!accepts(measurement)){close();return;}
            subscription=measurement.getDescriptor(CCCD);
            if(subscription==null||!g.setCharacteristicNotification(measurement,true)){close();return;}
            intermediate=bp.getCharacteristic(uuid("2a36"))!=null;
            // Optional read. Never delay a result indefinitely for quality metadata.
            feature=bypassFeatures?null:bp.getCharacteristic(uuid("2a49"));
            try{
                if(feature!=null && (feature.getProperties()&BluetoothGattCharacteristic.PROPERTY_READ)!=0
                        && g.readCharacteristic(feature)){
                    main.postDelayed(featureDeadline,1800);
                    return;
                }
            }catch(RuntimeException ignored){}
            feature=null;
            prepareClock(g);
        }
        @Override public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] value,int status){
            featureResult(g,ch,value,status);
        }
        @Override public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic ch,int status){
            if(Build.VERSION.SDK_INT<33)featureResult(g,ch,ch.getValue(),status);
        }
        private void featureResult(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] value,int status){
            if(!current(g)||feature==null||ch!=feature)return;
            main.removeCallbacks(featureDeadline);feature=null;
            if(status==0&&value!=null&&value.length>=2)features=(value[0]&255)|((value[1]&255)<<8);
            prepareClock(g);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic ch,int status){
            clockWritten(g,ch,status);
        }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
            if(!current(g)||d!=subscription)return;
            if(status!=0){close();return;}
            state="Connected · waiting for readings";
            arm(30000);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] value){
            received(g,ch,value);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch){
            if(Build.VERSION.SDK_INT<33)received(g,ch,ch.getValue());
        }
    };
    private void prepareClock(BluetoothGatt g){
            clock=null;
            for(BluetoothGattService s:g.getServices()){
                BluetoothGattCharacteristic c=s.getCharacteristic(CLOCK);
                if(c!=null&&(c.getProperties()&(BluetoothGattCharacteristic.PROPERTY_WRITE|BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE))!=0){clock=c;break;}
            }
            if(clock!=null&&setClock(g)){clockPending=true;arm(7000);}
            else {
                prefs(CuffService.this).edit().putBoolean("clockSet",false).apply();
                subscribe(g);
            }
        }
    private void clockWritten(BluetoothGatt g,BluetoothGattCharacteristic ch,int status){
            if(!current(g)||!clockPending||ch!=clock||!CLOCK.equals(ch.getUuid()))return;
            clockPending=false;
            SharedPreferences.Editor p=prefs(CuffService.this).edit().putBoolean("clockSet",status==0);
            if(status==0)p.putString("zone",ZoneId.systemDefault().getId());
            p.apply();
            subscribe(g);
        }
    private void received(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
        if(!current(g)||!accepts(ch))return;
        // Extend the quiet timeout for every indication, even a failed result.
        arm(30000);
        Pressure.Result result=Pressure.decode(bytes,packetZone,System.currentTimeMillis());
        if(result.reading()!=null)state="Receiving saved readings";
        PressureSync.receive(this,result,features,intermediate);
    }

    // Only these two GATT writes are permitted, and only after Android confirms the bond.
    @SuppressWarnings("deprecation")
    private boolean setClock(BluetoothGatt g){
        if(!current(g)||clock==null||!CLOCK.equals(clock.getUuid()))return false;
        byte[] time=Pressure.clock(LocalDateTime.now());
        int type=(clock.getProperties()&BluetoothGattCharacteristic.PROPERTY_WRITE)!=0?
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT:BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        if(Build.VERSION.SDK_INT>=33)return g.writeCharacteristic(clock,time,type)==BluetoothStatusCodes.SUCCESS;
        clock.setWriteType(type);
        return clock.setValue(time)&&g.writeCharacteristic(clock);
    }
    @SuppressWarnings("deprecation")
    private void subscribe(BluetoothGatt g){
        if(!current(g)||!accepts(measurement)||subscription==null||subscription.getCharacteristic()!=measurement
                ||!CCCD.equals(subscription.getUuid()))return;
        int properties=measurement.getProperties();
        boolean indicate=(properties&BluetoothGattCharacteristic.PROPERTY_INDICATE)!=0;
        if(!indicate&&(properties&BluetoothGattCharacteristic.PROPERTY_NOTIFY)==0){close();return;}
        byte[] value=indicate?BluetoothGattDescriptor.ENABLE_INDICATION_VALUE:BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        boolean sent=Build.VERSION.SDK_INT>=33?g.writeDescriptor(subscription,value)==BluetoothStatusCodes.SUCCESS:
            subscription.setValue(value)&&g.writeDescriptor(subscription);
        if(!sent)close();else arm(10000);
    }
}
