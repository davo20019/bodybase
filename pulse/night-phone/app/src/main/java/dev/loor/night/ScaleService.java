package dev.loor.night;

import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import java.util.*;

/** Listen only for the selected scale. Never pair, query history or look for firmware services. */
@SuppressLint("MissingPermission")
public final class ScaleService extends Service {
    static final DeviceProfile DEVICE=DeviceProfile.get("qn_scale");
    private static UUID id(String n){return UUID.fromString("0000"+n+"-0000-1000-8000-00805f9b34fb");}
    private static final UUID QN=DEVICE.service(), LIVE=DEVICE.data(), COMMAND=id("fff2"), CCCD=id("2902");
    static volatile String state="";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("renpho",MODE_PRIVATE);}
    static void restore(Context c){
        prompt(c);
        if(prefs(c).getBoolean("enabled",false)&&state.isEmpty()&&MeterService.allowed(c)){
            try{c.startForegroundService(new Intent(c,ScaleService.class));}
            catch(RuntimeException e){prefs(c).edit().putString("issue","Open Weight to resume").apply();}
        }
    }
    static void prompt(Context c){
        var nm=c.getSystemService(NotificationManager.class);
        if(ScaleStore.get(c).review()==null){nm.cancel(75);return;}
        if(!nm.areNotificationsEnabled())return;
        nm.createNotificationChannel(new NotificationChannel("scale_review","Confirm weigh-ins",NotificationManager.IMPORTANCE_DEFAULT));
        var open=PendingIntent.getActivity(c,75,new Intent(c,ScaleActivity.class).putExtra("review",true),
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        nm.notify(75,new Notification.Builder(c,"scale_review").setSmallIcon(R.drawable.ic_scale)
            .setVisibility(Notification.VISIBILITY_SECRET).setOnlyAlertOnce(true).setContentTitle("Is this you?")
            .setContentText("Review a weigh-in before saving it.").setContentIntent(open).build());
    }

    private final Handler main=new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private String address;
    private long cooldown;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic live,command;
    private BluetoothGattDescriptor subscription;
    private final Queue<byte[]> queue=new ArrayDeque<>();
    private QnScale protocol;
    private GuestMode.State connected;
    private boolean writing,stopped,capture,encoded;
    private BluetoothGattCharacteristic reading;
    private int battery,readStep;
    private String firmware;
    private final Runnable readInfo=()->{
        if(link!=null&&current(link)&&capture&&subscription==null&&!writing&&reading==null&&queue.isEmpty())readOptional(link);
    };
    private PowerManager.WakeLock wake;
    private final Runnable timeout=()->finishLink("No final weight. Step off and try again.",2000);
    private final Runnable restart=this::listen;
    private final ScanCallback scan=new ScanCallback(){
        @Override public void onScanResult(int type,ScanResult r){
            if(scanner==null||stopped||link!=null||!r.isConnectable()||!address.equals(r.getDevice().getAddress())
                ||SystemClock.elapsedRealtime()<cooldown||!MeterService.allowed(ScaleService.this))return;
            try{
                state="Connecting to scale";
                connected=GuestMode.get(ScaleService.this).state();
                protocol=new QnScale(prefs(ScaleService.this).getInt("display",0));
                capture=prefs(ScaleService.this).getBoolean("signals",true);
                var ad=r.getScanRecord();
                encoded=QnScale.encoded(address,ad==null?null:ad.getManufacturerSpecificData(65535));
                battery=-1;firmware=null;readStep=0;
                link=r.getDevice().connectGatt(ScaleService.this,false,callback,BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK,main);
                if(link==null)throw new IllegalStateException();
                main.postDelayed(timeout,30000);
            }catch(RuntimeException e){finishLink("Could not connect. Will retry.",2000);}
        }
        @Override public void onScanFailed(int error){
            scanner=null;
            if(!stopped){state="Restarting Bluetooth scan";main.postDelayed(restart,31000);}
        }
    };
    private void listen(){
        if(stopped||scanner!=null||!MeterService.allowed(this))return;
        if(!adapter.isEnabled()){state="Waiting for Bluetooth";return;}
        try{
            scanner=adapter.getBluetoothLeScanner();
            var filter=new ScanFilter.Builder().setDeviceAddress(address).build();
            var settings=new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build();
            scanner.startScan(Collections.singletonList(filter),settings,scan);
            state="Listening for your scale";
        }catch(RuntimeException e){scan.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);}
    }
    private void stopScan(){
        main.removeCallbacks(restart);
        if(scanner!=null)try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
        scanner=null;
    }
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            if(stopped||address==null)return;
            if(!MeterService.allowed(c)){stopSelf();return;}
            if(adapter.isEnabled())listen();
            else{stopScan();finishLink(null,0);state="Waiting for Bluetooth";}
        }
    };
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();
        adapter=getSystemService(BluetoothManager.class).getAdapter();
        var filter=new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,RECEIVER_EXPORTED);
        else registerReceiver(changes,filter);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String selected=prefs(this).getString("address",null);
        if(!prefs(this).getBoolean("enabled",false)||!MeterService.allowed(this)||adapter==null||
           !BluetoothAdapter.checkBluetoothAddress(selected)){
            stopSelf();return START_NOT_STICKY;
        }
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("scale","Scale connection",NotificationManager.IMPORTANCE_LOW));
        var open=PendingIntent.getActivity(this,74,new Intent(this,ScaleActivity.class),PendingIntent.FLAG_IMMUTABLE);
        startForeground(74,new Notification.Builder(this,"scale").setSmallIcon(R.drawable.ic_scale)
            .setContentTitle("BodyReadout").setContentText("Listening for RENPHO ES-CS20M")
            .setVisibility(Notification.VISIBILITY_SECRET).setOngoing(true).setContentIntent(open).build());
        if(!selected.equals(address)){stopScan();finishLink(null,0);address=selected;}
        listen();
        return START_STICKY;
    }
    @Override public void onDestroy(){
        stopped=true;stopScan();finishLink(null,0);state="";
        unregisterReceiver(changes);super.onDestroy();
    }
    private void finishLink(String issue,long delay){
        main.removeCallbacks(timeout);
        BluetoothGatt old=link;link=null;live=command=null;subscription=null;protocol=null;
        writing=false;queue.clear();reading=null;main.removeCallbacks(readInfo);
        if(old!=null){
            try{old.disconnect();}catch(RuntimeException ignored){}
            try{old.close();}catch(RuntimeException ignored){}
        }
        if(wake!=null&&wake.isHeld())wake.release();
        wake=null;
        cooldown=SystemClock.elapsedRealtime()+delay;
        if(issue!=null)prefs(this).edit().putString("issue",issue).apply();
        if(!stopped)state="Listening for your scale";
    }
    private boolean current(BluetoothGatt g){
        return !stopped&&g==link&&MeterService.allowed(this)&&address.equals(g.getDevice().getAddress())
            &&prefs(this).getBoolean("enabled",false);
    }
    private final BluetoothGattCallback callback=new BluetoothGattCallback(){
        @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
            if(!current(g))return;
            if(status!=0||next==BluetoothProfile.STATE_DISCONNECTED){finishLink("Disconnected before final weight",1200);return;}
            if(next!=BluetoothProfile.STATE_CONNECTED)return;
            wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"BodyReadout:Scale");
            wake.acquire(32000);
            try{if(!g.discoverServices())throw new IllegalStateException();}
            catch(RuntimeException e){finishLink("Could not check scale",2000);}
        }
        @Override public void onServicesDiscovered(BluetoothGatt g,int status){
            if(!current(g))return;
            var service=g.getService(QN);
            if(status!=0||service==null||(live=service.getCharacteristic(LIVE))==null||
               (command=service.getCharacteristic(COMMAND))==null||(subscription=live.getDescriptor(CCCD))==null||
               (live.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)==0||
               (command.getProperties()&(BluetoothGattCharacteristic.PROPERTY_WRITE|BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE))==0){
                finishLink("QN profile unavailable. Check your scale.",15000);return;
            }
            state="Waiting for final weight";
            try{
                byte[] value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
                if(!g.setCharacteristicNotification(live,true))throw new IllegalStateException();
                boolean ok=Build.VERSION.SDK_INT>=33?g.writeDescriptor(subscription,value)==BluetoothStatusCodes.SUCCESS:
                    subscription.setValue(value)&&g.writeDescriptor(subscription);
                if(!ok)throw new IllegalStateException();
            }catch(RuntimeException e){finishLink("Scale subscription failed",2000);}
        }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
            if(!current(g)||d!=subscription)return;
            if(status!=0){finishLink("Scale subscription failed",2000);return;}
            subscription=null;sendNext(g);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status){
            if(!current(g)||c!=command)return;
            if(status!=0){finishLink("Scale did not accept setup",2000);return;}
            writing=false;sendNext(g);
        }
        @Override public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value,int status){
            info(g,c,value,status);
        }
        @Override public void onCharacteristicRead(BluetoothGatt g,BluetoothGattCharacteristic c,int status){
            if(Build.VERSION.SDK_INT<33)info(g,c,c.getValue(),status);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] bytes){
            receive(g,c,bytes);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){
            if(Build.VERSION.SDK_INT<33)receive(g,c,c.getValue());
        }
    };
    private void info(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value,int status){
        if(!current(g)||reading!=c)return;
        reading=null;
        if(status==0&&value!=null){
            if(c.getUuid().equals(id("2a19"))&&value.length==1&&(value[0]&255)<=100)battery=value[0]&255;
            if(c.getUuid().equals(id("2a26"))){
                String text=new String(value,java.nio.charset.StandardCharsets.US_ASCII).trim();
                if(text.matches("[A-Za-z0-9._ +()/-]{1,40}"))firmware=text;
            }
        }
        sendNext(g);
    }
    // After setup, try the two optional standard read-only characteristics.
    // Never block receipt or storage of the final notification on either read.
    private void readOptional(BluetoothGatt g){
        while(readStep<2){
            boolean level=readStep++==0;
            try{
                var service=g.getService(id(level?"180f":"180a"));
                if(service==null)continue;
                var field=service.getCharacteristic(id(level?"2a19":"2a26"));
                if(field!=null&&(field.getProperties()&BluetoothGattCharacteristic.PROPERTY_READ)!=0
                   &&g.readCharacteristic(field)){reading=field;return;}
            }catch(RuntimeException ignored){}
        }
    }
    private void sendNext(BluetoothGatt g){
        if(!current(g)||subscription!=null||writing||reading!=null)return;
        if(queue.isEmpty()){
            if(capture&&readStep>0)readOptional(g);
            return;
        }
        byte[] reply=queue.remove();
        int type=(command.getProperties()&BluetoothGattCharacteristic.PROPERTY_WRITE)!=0?
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT:BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        try{
            writing=true;
            boolean ok;
            if(Build.VERSION.SDK_INT>=33)ok=g.writeCharacteristic(command,reply,type)==BluetoothStatusCodes.SUCCESS;
            else{command.setWriteType(type);ok=command.setValue(reply)&&g.writeCharacteristic(command);}
            if(!ok)throw new IllegalStateException();
        }catch(RuntimeException e){finishLink("Unable to start weigh-in",2000);}
    }
    private void receive(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
        if(!current(g)||ch!=live)return;
        long now=System.currentTimeMillis();
        if(capture&&bytes!=null&&bytes.length>=4&&(bytes[0]==0x21||bytes[0]==0x10)&&readStep==0&&!main.hasCallbacks(readInfo))
            main.postDelayed(readInfo,200);
        var reply=protocol.reply(bytes,now);
        if(reply!=null){queue.add(reply);sendNext(g);return;}
        int weight=protocol.finalWeight(bytes);
        if(weight==0)return;
        try{
            var decision=GuestMode.get(this).weight(connected,now);
            if(decision==GuestMode.Weight.SKIP){finishLink(null,8500);return;}
            boolean include=capture&&prefs(this).getBoolean("signals",true);
            ScaleStore.get(this).receive(include?new QnScale.Reading(now,weight,QnScale.hex(bytes),encoded,
                battery>=0?battery:protocol.battery(),firmware):new QnScale.Reading(now,weight),decision);
            prefs(this).edit().remove("issue").apply();
        }catch(RuntimeException e){finishLink("Could not save. Check phone storage.",2000);return;}
        finishLink(null,8500);
        PressureSync.retry(this);
        prompt(this);
    }
}
