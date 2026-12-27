package dev.loor.night;

import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import static android.bluetooth.BluetoothGatt.GATT_SUCCESS;

/** Manual or scheduled and bounded. The CPAP controls therapy independently. */
@SuppressLint("MissingPermission")
public final class AirService extends Service implements Air11.Sink {
    private static final UUID CCCD=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final ExecutorService disk=Executors.newSingleThreadExecutor();
    static volatile String state="";
    static volatile boolean active,needPin;
    private static volatile AirService current;
    private final Handler h=new Handler(Looper.getMainLooper());
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic tx,rx;
    private BluetoothGattDescriptor config;
    private String address,stage;
    private Air11 protocol;
    private final Queue<byte[]> chunks=new ArrayDeque<>();
    private int mtu=23,writeType,blocks,values;
    private boolean pair,test,writing,discovering,done,streaming;
    private long started,autoEnd;
    private AirGate gate;
    private boolean summaryOnly,readingSummary,attempted;
    private static final String FETCH="summary";
    private final Runnable summaryTimeout=()->{
        if(protocol!=null)protocol.cancelSummary();
        summary(null,"Summary timed out · Try again near the machine");
    };
    static boolean canRead(){
        return current==null||(!current.readingSummary&&current.streaming&&current.gate!=null&&!current.gate.recording());
    }
    static boolean summaryActive(){return current!=null&&current.summaryOnly;}
    static void fetch(Context c){
        if(!canRead())return;
        if(current!=null){current.readNow();return;}
        try{
            c.startForegroundService(new Intent(c,AirService.class).setAction(FETCH)
                .putExtra("address",AirStore.prefs(c).getString("address","")).putExtra("test",false));
        }catch(RuntimeException e){AirStore.prefs(c).edit().putString("summaryStatus","Open Pulse Night to sync").apply();}
    }
    private void readNow(){
        attempted=true;readingSummary=true;
        AirStore.prefs(this).edit().putString("summaryStatus","Reading machine summary…").apply();
        h.postDelayed(summaryTimeout,35000);
        try{protocol.readSummary();}catch(Exception e){summary(null,"Summary request failed");}
    }
    @Override public void summary(JsonArray days,String result){
        h.removeCallbacks(summaryTimeout);readingSummary=false;
        Context app=getApplicationContext();
        if(days==null||days.size()==0){
            AirStore.prefs(app).edit().putString("summaryStatus",result).apply();
        }else{
            AirStore.prefs(app).edit().putString("summaryStatus","Saving summary…").apply();
            disk.execute(()->{
                try{
                    AirStore.summary(app,days);
                    AirStore.prefs(app).edit().putString("summaryStatus","Summary received").apply();
                }catch(Exception e){
                    AirStore.prefs(app).edit().putString("summaryStatus","Phone storage unavailable").apply();
                }
            });
        }
        if(summaryOnly)finish(result);
    }
    static void endAutomatic(){
        if(current!=null&&current.gate!=null)current.finish("Automatic recording ended");
    }
    private JsonArray rows=new JsonArray();
    private final Set<String> seen=new LinkedHashSet<>();
    private final Runnable timeout=()->lost("Timed out · "+stage);
    private void lost(String reason){
        if(!done&&gate!=null&&AirSchedule.retry(this))reason+=" · Retrying in 15 min";
        finish(reason);
    }
    private final Runnable end=()->finish(values>0?"Recording complete":"No readings · Machine may be idle");
    private final Runnable nextWrite=()->{writing=false;write();};
    private PowerManager.WakeLock wake;
    private void waitFor(String label,int seconds){
        stage=label;state=label;h.removeCallbacks(timeout);h.postDelayed(timeout,seconds*1000L);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null||"stop".equals(i.getAction())){
            if(i!=null&&!summaryOnly)AirSchedule.skipTonight(this);
            finish("Recording stopped");return START_NOT_STICKY;
        }
        if(active||done)return START_NOT_STICKY;
        active=true;current=this;
        try{
            pair=i.getBooleanExtra("pair",false);
            test=pair||i.getBooleanExtra("test",true)||!AirStore.prefs(this).getBoolean("tested",false);
            address=i.getStringExtra("address");
            summaryOnly=FETCH.equals(i.getAction());
            if(summaryOnly){
                Air11.check(!pair&&!test&&AirStore.prefs(this).contains("box")
                    &&address.equals(AirStore.prefs(this).getString("address","")));
                readingSummary=true;
                AirStore.prefs(this).edit().putString("summaryStatus","Reading machine summary…").apply();
            }
            if(i.getBooleanExtra("automatic",false)){
                if(pair||test||!AirSchedule.ready(this)||!address.equals(AirStore.prefs(this).getString("address",""))){
                    finish("Automatic start unavailable");return START_NOT_STICKY;
                }
                autoEnd=new AirWindow(java.time.ZonedDateTime.now()).stop;
                gate=new AirGate();
            }
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("air11","CPAP recording",NotificationManager.IMPORTANCE_LOW));
            var open=PendingIntent.getActivity(this,411,new Intent(this,AirActivity.class),PendingIntent.FLAG_IMMUTABLE);
            var stop=PendingIntent.getService(this,412,new Intent(this,AirService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
            startForeground(411,new Notification.Builder(this,"air11").setSmallIcon(R.drawable.ic_breath)
                .setContentTitle("Pulse Night · Bluetooth").setContentText(summaryOnly?"Reading CPAP summary":gate==null?"Tap for CPAP recording status":"Automatic CPAP monitoring · Tap for status")
                .setContentIntent(open).setOngoing(true).setVisibility(Notification.VISIBILITY_SECRET)
                .addAction(new Notification.Action.Builder(null,summaryOnly?"Cancel sync":"Stop recording",stop).build()).build());
            waitFor("Connecting to Air11",20);
            BluetoothDevice device=getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(address);
            gatt=device.connectGatt(this,false,callback,BluetoothDevice.TRANSPORT_LE);
            if(gatt==null)lost("Bluetooth unavailable");
        }catch(RuntimeException e){finish("Check Bluetooth and Nearby devices access");}
        return START_NOT_STICKY;
    }
    static void enter(byte[] code){
        AirService s=current;
        try{
            if(s!=null&&needPin&&!s.done){
                needPin=false;s.waitFor("Verifying pairing",18);s.protocol.confirm(code);
            }
        }catch(Exception e){if(s!=null)s.finish("Pairing did not complete");}
        finally{Arrays.fill(code,(byte)0);}
    }
    @Override public void pin(){waitFor("Enter the code on your CPAP",60);needPin=true;}
    @Override public void verified(Air11.Pair saved)throws Exception{
        AirStore.save(this,address,saved);
        waitFor("Paired · Requesting live data",18);
    }
    @Override public void ready(){
        waitFor("Connected · Waiting for samples",25);
    }
    @Override public void data(JsonObject row){
        if(!streaming){
            streaming=true;started=SystemClock.elapsedRealtime();
            long duration=test?60000:12*3600000L;
            h.postDelayed(end,duration);
            if(test){
                wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Pulse:airCheck");
                wake.acquire(duration+3000);
            }
        }
        h.removeCallbacks(timeout);stage="No new CPAP data";h.postDelayed(timeout,25000);
        row.addProperty("received_ms",System.currentTimeMillis());
        if(gate!=null){
            if(System.currentTimeMillis()>=autoEnd){finish("Automatic recording ended");return;}
            boolean before=gate.recording();
            gate.accept(row,this::capture);
            if(!gate.recording()){
                if(before)flush();
                state="Standby · Waiting for airflow";
                // Only after a full idle interval. Never interrupt a live recording.
                if(!attempted&&SystemClock.elapsedRealtime()-started>=20000&&java.time.LocalTime.now().getHour()>=6
                        &&(before||blocks==0))readNow();
                return;
            }
        }else capture(row);
        state=(test?"Checking · "+Math.max(0,60-(SystemClock.elapsedRealtime()-started)/1000)+" s left":"Recording")
            +"\n"+blocks+" packets · "+seen.size()+" signals";
    }
    private void capture(JsonObject row){
        for(String s:Air11.SIGNALS)if(row.has(s)){
            for(JsonElement x:row.getAsJsonArray(s))if(!x.isJsonNull()){seen.add(s);values++;break;}
        }
        rows.add(row);blocks++;
        if(rows.size()>=(test?15:60))flush();
    }
    private void flush(){
        if(rows.size()==0)return;
        JsonArray part=rows;rows=new JsonArray();
        Context c=getApplicationContext();
        disk.execute(()->{
            try{AirStore.queue(c,part,test);}
            catch(Exception e){
                AirStore.prefs(c).edit().putBoolean("storageError",true).apply();
                h.post(()->finish("Storage error · Some samples were lost"));
            }
        });
    }
    private void finish(String result){
        if(done)return;
        if(readingSummary)AirStore.prefs(this).edit().putString("summaryStatus",summaryOnly?result:"Summary interrupted").apply();
        done=true;needPin=false;current=null;
        h.removeCallbacksAndMessages(null);
        if(gatt!=null){
            try{gatt.disconnect();}catch(RuntimeException ignored){}
            try{gatt.close();}catch(RuntimeException ignored){}
            gatt=null;
        }
        if(wake!=null&&wake.isHeld())wake.release();
        flush();
        if(blocks>0){
            result+="\n"+blocks+" packets · "+seen.size()+" signals";
            if(seen.isEmpty())result+=" · No usable values";
            else if(test&&blocks>=10)AirStore.prefs(this).edit().putBoolean("tested",true).apply();
        }
        state=result;active=false;
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){finish("Recording ended");super.onDestroy();}
    @Override public void send(byte[] data){
        int size=Math.min(mtu-3,512);
        for(int i=0;i<data.length;i+=size)chunks.add(Arrays.copyOfRange(data,i,Math.min(data.length,i+size)));
        write();
    }
    private void write(){
        if(done||writing||chunks.isEmpty())return;
        try{
            byte[] b=chunks.remove();writing=true;
            boolean ok;
            if(Build.VERSION.SDK_INT>=33)ok=gatt.writeCharacteristic(tx,b,writeType)==BluetoothStatusCodes.SUCCESS;
            else{tx.setWriteType(writeType);tx.setValue(b);ok=gatt.writeCharacteristic(tx);}
            if(!ok)finish("Bluetooth transfer unavailable");
        }catch(RuntimeException e){finish("Bluetooth transfer interrupted");}
    }
    private void discover(){
        if(done||discovering)return;
        discovering=true;
        try{if(!gatt.discoverServices())finish("Service discovery failed");}
        catch(RuntimeException e){finish("Bluetooth unavailable");}
    }
    private interface Step{void run()throws Exception;}
    private void on(BluetoothGatt link,Step step){
        h.post(()->{
            if(done||link!=gatt)return;
            try{step.run();}
            catch(Exception e){finish("Could not complete this step · "+stage);}
        });
    }
    private final BluetoothGattCallback callback=new BluetoothGattCallback(){
        @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
            on(g,()->{
                if(status!=GATT_SUCCESS||next==BluetoothProfile.STATE_DISCONNECTED){lost("Disconnected · "+stage);return;}
                if(next!=BluetoothProfile.STATE_CONNECTED)return;
                waitFor("Checking Air11 service",18);
                if(g.requestMtu(247))h.postDelayed(AirService.this::discover,2500);else discover();
            });
        }
        @Override public void onMtuChanged(BluetoothGatt g,int size,int status){
            on(g,()->{if(status==GATT_SUCCESS&&size>=23)mtu=size;discover();});
        }
        @Override public void onServicesDiscovered(BluetoothGatt g,int status){
            on(g,()->{
                var s=g.getService(Air11.SERVICE);
                if(status!=GATT_SUCCESS||s==null){finish("Air11 service unavailable");return;}
                tx=s.getCharacteristic(Air11.TX);rx=s.getCharacteristic(Air11.RX);
                Air11.check(tx!=null&&rx!=null);
                int flags=tx.getProperties();
                Air11.check((flags&12)!=0);
                writeType=(flags&BluetoothGattCharacteristic.PROPERTY_WRITE)!=0?
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT:BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
                config=rx.getDescriptor(CCCD);Air11.check(config!=null&&g.setCharacteristicNotification(rx,true));
                byte[] enable=(rx.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)!=0?
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE:BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
                if(Build.VERSION.SDK_INT>=33)Air11.check(g.writeDescriptor(config,enable)==BluetoothStatusCodes.SUCCESS);
                else{config.setValue(enable);Air11.check(g.writeDescriptor(config));}
            });
        }
        @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
            on(g,()->{
                Air11.check(d==config&&status==GATT_SUCCESS&&protocol==null);
                waitFor(pair?"Waiting for pairing code":"Restoring secure connection",20);
                protocol=new Air11(AirService.this);
                if(summaryOnly){protocol.summaryOnly();waitFor("Reading machine summary",45);}
                protocol.begin(pair?null:AirStore.load(AirService.this,address));
            });
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status){
            on(g,()->{Air11.check(c==tx&&status==GATT_SUCCESS);nextWrite.run();});
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value){
            if(Air11.RX.equals(c.getUuid())){byte[] b=value.clone();on(g,()->{if(protocol!=null&&c==rx)protocol.feed(b);});}
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){
            if(Build.VERSION.SDK_INT<33)onCharacteristicChanged(g,c,c.getValue());
        }
    };
}
