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
    static volatile boolean active,automatic;
    static volatile String message="",coach="";
    static final WorkoutDisplay display=new WorkoutDisplay();
    private Notification.Builder notification;
    private String lastStatus="";
    private void updateNotification(long now){
        String status=display.live()?display.status(now):"Listening for movement";
        if(status.equals(lastStatus))return;
        lastStatus=status;
        notification.setContentText(display.live()?display.name()+" · "+status:status)
            .setUsesChronometer(display.live()).setShowWhen(display.live())
            .setWhen(System.currentTimeMillis()-(now-started));
        getSystemService(NotificationManager.class).notify(8490,notification.build());
    }
    private volatile String watchId;
    private WorkoutPulse watchPulse;
    private GymPulse strap;
    private long lastFrame,lastPulse,lastRecoverySample;
    private boolean recovering;
    private final AtomicBoolean polling=new AtomicBoolean();
    private void pollWatch(){
        String key=watchId;
        if(key==null||!polling.compareAndSet(false,true))return;
        GymStore.disk.execute(()->{
            try{
                String[] sample=PhoneHost.call(this,"pulse").split(",");
                if(sample.length==2){
                    long elapsed=SystemClock.elapsedRealtime();
                    long age=System.currentTimeMillis()-Long.parseLong(sample[0]);
                    if(age>=0&&age<=5000){
                        var reading=new WorkoutPulse("watch",Integer.parseInt(sample[1]),elapsed-age);
                        main.post(()->{if(key.equals(watchId))watchPulse=reading;});
                    }
                }
            }catch(RuntimeException ignored){
                main.post(()->{if(key.equals(watchId))watchPulse=null;});
            }
            finally{polling.set(false);}
        });
    }
    private WorkoutPulse currentPulse(long now){
        return WorkoutPulse.select(now,strap==null?null:strap.latest(),watchId==null?null:watchPulse);
    }
    static volatile long started;
    static final String FINISH="finish";
    private final Handler main=new Handler(Looper.getMainLooper());
    private GymStore.Machine machine;
    private final Map<String,MachineLink> links=new LinkedHashMap<>();
    private boolean saving;
    static boolean idle(){return active&&automatic&&started==0&&!message.startsWith("Saving");}
    static void restore(Context c){
        if(PhoneHost.LOCAL&&!active&&MeterService.allowed(c)&&!GymStore.automatic(c).isEmpty()){
            try{c.startForegroundService(new Intent(c,GymService.class).putExtra("automatic",true));}
            catch(RuntimeException ignored){message="Open BodyReadout to resume automatic workouts";}
        }
    }
    private void listen(List<GymStore.Machine> machines){
        for(var d:machines)links.put(d.address(),new MachineLink(d));
        for(var l:links.values())l.connect();
    }
    private void disconnect(){
        for(var l:links.values())l.close();
        links.clear();
    }
    private long opened,wall,moving;
    private boolean closed;
    private GymLog log;
    private final AtomicBoolean failed=new AtomicBoolean();

    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&FINISH.equals(intent.getAction())){
            if(automatic)GymStore.stopAutomatic(this);
            finish(automatic?"Automatic recording off":"No movement recorded");return START_NOT_STICKY;
        }
        GymStore.loadUnits(this);
        if(closed||saving||active&&(!automatic||started>0))return automatic?START_STICKY:START_NOT_STICKY;
        boolean home=PhoneHost.LOCAL&&(intent==null||intent.getBooleanExtra("automatic",false));
        if(!home&&intent==null){stopSelf();return START_NOT_STICKY;}
        if(active){disconnect();main.removeCallbacks(tick);}
        automatic=home;
        List<GymStore.Machine> targets;
        if(home)targets=GymStore.automatic(this);
        else{
            var d=new GymStore.Machine(intent.getStringExtra("address"),intent.getStringExtra("name"),
                intent.getStringExtra("kind"),intent.getIntExtra("mode",FitnessData.TWO_DAYS),0);
            targets=GymStore.eligible(this,d)?List.of(d):List.of();
        }
        if(!MeterService.allowed(this)||targets.isEmpty()){
            message=targets.isEmpty()?"Automatic recording off":"Allow Nearby devices to connect";
            active=automatic=false;stopSelf();return START_NOT_STICKY;
        }
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("gym","Gym workouts",NotificationManager.IMPORTANCE_LOW));
        var open=PendingIntent.getActivity(this,8490,new Intent(this,DevicesActivity.class),PendingIntent.FLAG_IMMUTABLE);
        var stop=PendingIntent.getService(this,8491,new Intent(this,GymService.class).setAction(FINISH),PendingIntent.FLAG_IMMUTABLE);
        notification=new Notification.Builder(this,"gym").setSmallIcon(R.drawable.ic_health)
            .setVisibility(Notification.VISIBILITY_SECRET).setContentTitle(automatic?"BodyReadout · Home recorder":"BodyReadout · Gym workout")
            .setContentText("Listening for movement").setContentIntent(open).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,automatic?"Stop recording":"Finish workout",stop).build()).setOnlyAlertOnce(true);
        startForeground(8490,notification.build());
        active=true;started=0;
        wall=System.currentTimeMillis();opened=SystemClock.elapsedRealtime();
        listen(targets);main.post(tick);
        return automatic?START_STICKY:START_NOT_STICKY;
    }
    private final Runnable tick=new Runnable(){
        public void run(){
            if(closed)return;
            long now=SystemClock.elapsedRealtime();
            updateNotification(now);
            if(failed.get()){finish("Storage error");return;}
            if(!automatic&&started==0&&now-opened>120000){finish("No movement detected. Wake the machine and try again.");return;}
            if(PhoneHost.LOCAL&&started>0){
                pollWatch();
                var hr=currentPulse(now);
                if(hr!=null&&now-lastFrame>=1000&&hr.at()>lastRecoverySample&&hr.at()>lastFrame){
                    lastRecoverySample=hr.at();
                    var sample=new FitnessData.Sample();
                    sample.pulse=hr.bpm();display.pulse(hr.bpm(),hr.at());
                    append(sample,hr.at(),hr);
                }
                if(now-moving>=10000&&lastPulse>0&&lastPulse>=moving-10000)recovering=true;
                if(recovering&&now-moving>=60000&&hr!=null){
                    display.recover();
                    message="Measuring pulse recovery · resume or finish";
                }
            }
            if((automatic?started>0&&now-started>=GymLog.LIMIT:now-opened>=GymLog.LIMIT)||started>0&&now-moving>=(recovering?126000:"treadmill".equals(machine.kind())?120000:60000)){
                if(automatic)nextWorkout();else finish("Workout ended");
                return;
            }
            main.postDelayed(this,1000);
        }
    };
    private final class MachineLink {
        final GymStore.Machine machine;
        private final Runnable reconnect=this::connect;
        private BluetoothGatt link;
        private BluetoothGattCharacteristic data,extra;
        private byte[] vendor;
        private FitnessData parser;
        private DeviceProfile profile;
        private DeviceAdapter decoder;
        private boolean closed;
        private String status;
        MachineLink(GymStore.Machine machine){this.machine=machine;}
        private void state(String next){
            status=next;
            if(started==0)message=String.join("\n",links.values().stream()
                .map(l->l.machine.name()+" · "+(l.status==null?"Waiting":l.status)).collect(java.util.stream.Collectors.toList()));
        }
        private final Runnable timeout=this::retry;
        private void connect(){
            if(closed||GymService.this.closed)return;
            state(automatic?"Waiting for machine":"Connecting");
            try{
                var adapter=getSystemService(BluetoothManager.class).getAdapter();
                if(adapter==null||!adapter.isEnabled()){retry();return;}
                parser=new FitnessData(machine.kind());
                link=adapter.getRemoteDevice(machine.address()).connectGatt(GymService.this,automatic,callbacks,
                    BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,main);
                if(link==null)throw new IllegalStateException();
                if(!automatic)arm();else main.postDelayed(timeout,120000);
            }catch(RuntimeException e){retry();}
        }
        private void arm(){main.removeCallbacks(timeout);main.postDelayed(timeout,20000);}
        void close(){
            closed=true;
            main.removeCallbacks(reconnect);
            disconnect();
        }
        private void disconnect(){
            main.removeCallbacks(timeout);
            var old=link;link=null;data=null;extra=null;vendor=null;
            if(old!=null){
                try{old.disconnect();}catch(RuntimeException ignored){}
                try{old.close();}catch(RuntimeException ignored){}
            }
        }
        private void retry(){
            if(closed||GymService.this.closed)return;
            if(machine.equals(GymService.this.machine))display.disconnect();
            disconnect();state("Waiting for Bluetooth");
            main.removeCallbacks(reconnect);main.postDelayed(reconnect,3500);
        }
        private final BluetoothGattCallback callbacks=new BluetoothGattCallback(){
            @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
                if(g!=link)return;
                if(status!=0||next==BluetoothProfile.STATE_DISCONNECTED){retry();return;}
                try{if(next==BluetoothProfile.STATE_CONNECTED){arm();if(!g.discoverServices())retry();}}
                catch(RuntimeException e){retry();}
            }
            @Override @SuppressWarnings("deprecation") public void onServicesDiscovered(BluetoothGatt g,int status){
                if(g!=link)return;
                if(status!=0){retry();return;}
                try{
                    var endpoint=DeviceEndpoint.find(g,machine.kind());
                    if(endpoint==null){
                        if(!automatic)finish("This machine does not share compatible workout data.");
                        else{retry();state("No compatible data");}
                        return;
                    }
                    profile=endpoint.profile();
                    decoder=profile.decoder().get();
                    data=endpoint.data();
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
                state("Connected");arm();
                if(!PhoneHost.LOCAL)return;
                UUID optional=profile.extra();
                if(optional!=null)try{
                    for(var svc:g.getServices()){
                        var ch=svc.getCharacteristic(optional);
                        if(ch==null||(ch.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)==0)continue;
                        var descriptor=ch.getDescriptor(FitnessData.id("2902"));
                        if(descriptor==null||!g.setCharacteristicNotification(ch,true))continue;
                        byte[] value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
                        if(Build.VERSION.SDK_INT>=33?g.writeDescriptor(descriptor,value)==BluetoothStatusCodes.SUCCESS:
                            descriptor.setValue(value)&&g.writeDescriptor(descriptor))extra=ch;
                        break;
                    }
                }catch(RuntimeException ignored){extra=null;}
            }
            @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
                receive(g,ch,bytes);
            }
            @Override @SuppressWarnings("deprecation") public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch){
                if(Build.VERSION.SDK_INT<33)receive(g,ch,ch.getValue());
            }
        };
        private void receive(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] bytes){
            if(g!=link||closed)return;
            if(ch==extra&&extra!=null){
                vendor=bytes!=null&&bytes.length>0&&bytes.length<=55?bytes.clone():null;
                return;
            }
            if(ch!=data)return;
            long now=SystemClock.elapsedRealtime();
            var s=parser.feed(DeviceAdapter.decode(decoder,bytes),now);
            if(s==null)return;
            arm();
            s.vendor=vendor;vendor=null;
            record(machine,s,now);
        }
    }
    private void record(GymStore.Machine source,FitnessData.Sample s,long now){
        if(started==0){
            if(!s.moving(source.kind()))return;
            machine=source;
        }else if(!machine.equals(source))return;
        lastFrame=now;
        if(s.moving(machine.kind())){
            if(started==0){
                started=now;display.begin(machine.kind(),now);
                if(PhoneHost.LOCAL){
                    var prefs=getSharedPreferences("gym-pulse",0);
                    String sensor=prefs.getString("address",null);
                    if(sensor!=null&&!sensor.equals(machine.address()))
                        strap=new GymPulse(this,sensor,prefs.getString("name",null));
                }
                if(PhoneHost.LOCAL&&WorkoutRelay.enabled(this)){
                    watchId=UUID.randomUUID().toString().replace("-","");
                    WatchControl.workout(this,"start",watchId);
                }
            }
            moving=now;recovering=false;message="Recording · "+machine.name();
        }else message=started>0?"Paused · resume moving or finish":"Connected · start moving";
        var external=currentPulse(now);
        if(external!=null&&!s.moving(machine.kind())){
            if(external.at()>lastRecoverySample)lastRecoverySample=external.at();
            else external=null;
        }
        if(external!=null)s.pulse=external.bpm();
        display.sample(s,watchId,now);
        updateNotification(now);
        append(s,now,external);
    }
    private void append(FitnessData.Sample s,long now,WorkoutPulse external){
        if(s.pulse!=null)lastPulse=now;
        long stamp=wall+(now-opened);
        String preferred=strap!=null?strap.source:watchId!=null?"watch":"machine";
        String source=external!=null?external.source():s.pulse!=null?"machine":"none";
        long age=external==null?0:now-external.at();
        GymStore.disk.execute(()->{
            if(failed.get())return;
            try{
                if(log==null)log=new GymLog(GymStore.dir(this),machine.kind());
                boolean written=log.append(stamp,s,source);
                if(PhoneHost.LOCAL&&written){
                    try{
                        String line=PhoneHost.call(this,"project",log.id,machine.kind(),s.row(stamp),
                            source,preferred,Long.toString(age));
                        if(stamp/1000%5==0)coach=line;
                    }catch(RuntimeException unavailable){coach="Live view unavailable · Recording continues";}
                }
            }catch(IOException e){failed.set(true);}
        });
    }
    // Serialize finalization behind the last sample. Reconnect after publication
    // so the next workout has a fresh parser, timestamp origin and journal ID.
    private void stopPulse(){
        display.end(SystemClock.elapsedRealtime());
        if(watchId!=null)WatchControl.workout(this,"stop",watchId);
        if(strap!=null){strap.close();strap=null;}
        watchId=null;watchPulse=null;coach="";recovering=false;lastPulse=0;
        lastFrame=lastRecoverySample=0;
    }
    private void nextWorkout(){
        saving=true;stopPulse();
        main.removeCallbacksAndMessages(null);
        disconnect();
        started=0;message="Saving workout…";
        updateNotification(SystemClock.elapsedRealtime());
        GymStore.disk.execute(()->{
            try{
                if(log!=null&&log.finish()){
                    main.post(()->{if(!failed.get())display.saved(SystemClock.elapsedRealtime());});
                    PressureSync.retry(this);
                }
            }catch(IOException e){failed.set(true);}
            finally{
                log=null;
                main.post(()->{
                    if(closed)return;
                    if(failed.get()){finish("Save interrupted. Check storage.");return;}
                    wall=System.currentTimeMillis();opened=SystemClock.elapsedRealtime();
                    saving=false;
                    var targets=GymStore.automatic(this);
                    if(targets.isEmpty()){stopSelf();active=automatic=false;return;}
                    listen(targets);main.post(tick);
                });
            }
        });
    }
    private void finish(String reason){
        if(closed)return;
        boolean resume=!automatic;
        closed=true;stopPulse();main.removeCallbacksAndMessages(null);disconnect();
        message=started>0?"Saving workout…":reason;
        var app=getApplicationContext();
        GymStore.disk.execute(()->{
            try{
                if(log!=null&&log.finish()){
                    if(!failed.get()){
                        GymStore.remember(app,machine,System.currentTimeMillis());
                        main.post(()->display.saved(SystemClock.elapsedRealtime()));
                    }
                    message=failed.get()?"Storage full · partial workout saved":"Workout saved";
                    PressureSync.retry(app);
                }else if(failed.get())message="Workout could not be saved. Check free storage.";
            }catch(IOException e){message="Save interrupted. Free storage and reopen BodyReadout.";}
            finally{main.post(()->{active=false;automatic=false;started=0;stopSelf();if(resume)main.post(()->restore(app));});}
        });
    }
    @Override public void onDestroy(){if(!closed&&active)finish("Workout interrupted");super.onDestroy();}
}
