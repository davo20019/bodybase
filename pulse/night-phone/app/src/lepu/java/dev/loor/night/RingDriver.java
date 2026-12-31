package dev.loor.night;

import android.app.Application;
import android.bluetooth.le.ScanResult;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.Observer;
import com.jeremyliao.liveeventbus.LiveEventBus;
import com.lepu.blepro.constants.Constant;
import com.lepu.blepro.event.EventMsgConst;
import com.lepu.blepro.event.InterfaceEvent;
import com.lepu.blepro.ext.BleServiceHelper;
import com.lepu.blepro.ext.oxy2.*;
import com.lepu.blepro.objs.Bluetooth;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

/** Viatom OxyII SDK session for firmware which negotiates encrypted transfers.
 * The SDK owns this connection, including encryption, clock sync and polling.
 * No BLE payloads, sensor values or link identifiers go to logs. */
final class RingDriver implements RingSession {
    private static final int OXY=Constant.OxyIIFileType.OXY;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static RingDriver active; // main thread only, SDK helper is process-wide
    private final Application app;
    private final Bluetooth target;
    private final int model;
    private final boolean preview;
    private final ArrayList<Runnable> observers=new ArrayList<>();
    private final ArrayBlockingQueue<Object> replies=new ArrayBlockingQueue<>(8);
    private final ArrayBlockingQueue<RingSync.Sample> readings=new ArrayBlockingQueue<>(1);
    private static final Object READY=new Object(),FAILED=new Object();
    private BleServiceHelper sdk;
    private boolean connecting,ready,polling;
    private volatile boolean closed;

    static RingSession create(Application app,ScanResult item,boolean live){
        String name=item.getScanRecord().getDeviceName();
        if(name==null)return null;
        String upper=name.toUpperCase(Locale.ROOT);
        if(!O2Ring.candidate(upper,false,false))return null;
        int model=upper.startsWith("S8-AW")?Bluetooth.MODEL_S8_AW:Bluetooth.MODEL_O2RING_S;
        return new RingDriver(app,new Bluetooth(model,name,item.getDevice(),item.getRssi(),item.getScanRecord()),live);
    }
    private RingDriver(Application app,Bluetooth target,boolean preview){
        this.app=app;
        this.target=target;
        this.preview=preview;
        model=target.getModel();
    }
    private <T> void observe(String key,Class<T> type,Observer<T> listener){
        var stream=LiveEventBus.get(key,type);
        stream.observeForever(listener);
        observers.add(()->stream.removeObserver(listener));
    }
    private void event(String key,java.util.function.Consumer<Object> accept){
        observe(key,InterfaceEvent.class,e->{
            if(!closed&&e!=null&&e.getModel()==model)accept.accept(e.getData());
        });
    }
    private void schedule(Runnable action){
        MAIN.post(()->{
            if(closed)return;
            try{action.run();}
            catch(RuntimeException|LinkageError problem){replies.offer(FAILED);}
        });
    }
    @Override public void start()throws Exception{
        schedule(()->{
            if(active!=null){replies.offer(FAILED);return;}
            active=this;
            LiveEventBus.config().setContext(app).enableLogger(false);
            sdk=BleServiceHelper.Companion.getBleServiceHelper();
            sdk.enableLiveEventBusLogger(false);
            observe(EventMsgConst.Ble.EventServiceConnectedAndInterfaceInit,Boolean.class,ok->{
                if(Boolean.TRUE.equals(ok))schedule(this::connect);
            });
            observe(EventMsgConst.Ble.EventBleDeviceReady,Integer.class,id->{
                if(id!=null&&id==model)schedule(this::connected);
            });
            event(InterfaceEvent.OxyII.EventOxyIISetTime,data->{
                if(Boolean.TRUE.equals(data))schedule(this::connected);
            });
            event(InterfaceEvent.OxyII.EventOxyIIRtData,data->{
                if(data instanceof RtData rt)reading(rt.getParam());
            });
            event(InterfaceEvent.OxyII.EventOxyIIRtParam,data->{
                if(data instanceof RtParam param)reading(param);
            });
            event(InterfaceEvent.OxyII.EventOxyIIGetFileList,data->{
                if(data instanceof FileList files&&files.getType()==OXY)replies.offer(files);
            });
            event(InterfaceEvent.OxyII.EventOxyIIReadFileError,data->replies.offer(FAILED));
            event(InterfaceEvent.OxyII.EventOxyIIReadingFileProgress,data->{
                if(data instanceof Integer p&&p>=0&&p<=100)replies.offer(p);
            });
            event(InterfaceEvent.OxyII.EventOxyIIReadFileComplete,data->{
                if(data instanceof FileContent file&&file.getType()==OXY)replies.offer(file);
            });
            if(sdk.checkService())connect();
            else sdk.initService(app).initLog(false);
        });
        if(replies.poll(18,TimeUnit.SECONDS)!=READY)
            throw new IOException("Couldn’t start the ring session. Wake the ring and retry.");
    }
    private void connect(){
        if(connecting)return;
        connecting=true;
        sdk.setInterfaces(model,false);
        sdk.connect(app,model,target.getDevice(),false,false,target);
    }
    private void connected(){
        if(ready||!connecting)return;
        ready=true;
        if(preview){sdk.startRtTask(model);polling=true;}
        replies.offer(READY);
    }
    private void reading(RtParam p){
        if(!polling||p==null)return;
        int oxygen=p.getSpo2(),pulse=p.getPr(),battery=p.getBatteryPercent();
        boolean contact=p.getSensorState()==1;
        readings.clear();
        var reading=new PulseOximeter.Reading(contact&&oxygen>=50&&oxygen<=100?oxygen:0,
            contact&&pulse>=25&&pulse<=220?pulse:0,battery>=0&&battery<=100?battery:-1);
        readings.offer(new RingSync.Sample(reading,RingSync.state(p.getSensorState(),p.getRunStatus())));
    }
    @Override public RingSync.Sample sample()throws Exception{
        var reading=readings.poll(10,TimeUnit.SECONDS);
        if(reading==null)throw new IOException("No live response. Wear the ring and reconnect.");
        return reading;
    }
    @Override public List<String> recordings()throws Exception{
        schedule(()->{
            if(polling){sdk.stopRtTask(model);polling=false;}
            sdk.oxyIIGetFileList(model,OXY);
        });
        if(!(replies.poll(12,TimeUnit.SECONDS) instanceof FileList files))
            throw new IOException("Couldn’t list recordings. Take the ring off and wait for the countdown.");
        var names=new TreeSet<String>(Comparator.reverseOrder());
        for(String stamp:files.getNames()){
            if(!stamp.matches("[0-9]{14}"))throw O2Ring.invalid();
            names.add(stamp);
        }
        return new ArrayList<>(names);
    }
    @Override public byte[] download(String stamp,IntConsumer progress)throws Exception{
        schedule(()->sdk.oxyIIReadFile(model,stamp,OXY));
        while(true){
            Object response=replies.poll(18,TimeUnit.SECONDS);
            if(response instanceof Integer p){progress.accept(p);continue;}
            if(response instanceof FileContent file&&stamp.equals(file.getName())&&file.getContent()!=null
                &&file.getContent().length<=1024*1024)return file.getContent();
            throw new IOException("Recording transfer interrupted. Keep the ring nearby and retry.");
        }
    }
    @Override public void close(){
        closed=true;
        MAIN.post(()->{
            if(active!=this)return;
            active=null;
            for(var remove:observers)remove.run();
            if(sdk!=null&&connecting){
                try{if(polling)sdk.stopRtTask(model);}catch(RuntimeException ignored){}
                try{sdk.disconnect(model,false);}catch(RuntimeException ignored){}
            }
        });
    }
}
