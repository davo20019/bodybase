package dev.loor.night;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.*;
import java.io.File;
import java.io.IOException;

/** An optional, read-only heart-rate connection for the current workout. */
@SuppressLint("MissingPermission")
final class GymPulse extends BluetoothGattCallback {
    private DeviceAdapter decoder;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Context app;
    private final String address;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic data;
    final String source;
    private WorkoutPulse latest;
    // Only accessed on GymStore.disk. RR capture must never interrupt the workout.
    private EcgRecording beats;
    private boolean failed;

    private void save(int[] ticks,long now){
        if(failed)return;
        if(PhoneHost.paused(app)||GuestMode.get(app).state().active()){
            endIntervals();
            return;
        }
        try{
            if(beats==null){
                File dir=EcgService.folder(app);
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                String model=source.equals("polar_h10")?"Polar H10":"Bluetooth HR";
                beats=new EcgRecording(new File(dir,now+".rr"),model,0,now);
            }
            beats.intervals(ticks,now);
        }catch(IOException e){failed=true;}
    }
    private void endIntervals(){
        if(beats==null)return;
        try{beats.close();}catch(IOException ignored){}
        beats=null;
    }

    GymPulse(Context context,String address,String advertisedName){
        app=context.getApplicationContext();
        this.address=address;
        source=WorkoutPulse.sensorType(advertisedName);
        connect();
    }
    WorkoutPulse latest(){return latest;}
    void close(){
        GymStore.disk.execute(this::endIntervals);
        main.removeCallbacksAndMessages(null);
        var old=link;link=null;data=null;latest=null;
        if(old!=null)try{old.close();}catch(RuntimeException ignored){}
    }
    private void retry(){
        close();
        main.postDelayed(this::connect,5000);
    }
    private void connect(){
        try{
            var adapter=app.getSystemService(BluetoothManager.class).getAdapter();
            link=adapter.getRemoteDevice(address).connectGatt(app,false,this,BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK,main);
            if(link==null){retry();return;}
            arm();
        }catch(RuntimeException e){retry();}
    }
    private void arm(){
        main.removeCallbacksAndMessages(null);
        main.postDelayed(this::retry,15000);
    }
    @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
        if(g!=link)return;
        try{
            if(status==0&&next==BluetoothProfile.STATE_CONNECTED&&g.discoverServices())return;
        }catch(RuntimeException ignored){}
        retry();
    }
    @Override @SuppressWarnings("deprecation") public void onServicesDiscovered(BluetoothGatt g,int status){
        if(g!=link)return;
        try{
            var endpoint=status==0?DeviceEndpoint.find(g,"heart_rate"):null;
            if(endpoint==null){close();return;}
            decoder=endpoint.profile().decoder().get();
            data=endpoint.data();
            var d=data.getDescriptor(FitnessData.id("2902"));
            byte[] bytes=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
            if(d!=null&&g.setCharacteristicNotification(data,true)&&(Build.VERSION.SDK_INT>=33?
                g.writeDescriptor(d,bytes)==BluetoothStatusCodes.SUCCESS:d.setValue(bytes)&&g.writeDescriptor(d)))return;
        }catch(RuntimeException ignored){}
        retry();
    }
    @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
        if(g==link&&status!=0)retry();
    }
    @Override @SuppressWarnings("deprecation") public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch){
        if(Build.VERSION.SDK_INT<33)onCharacteristicChanged(g,ch,ch.getValue());
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] packet){
        if(g!=link||ch!=data)return;
        packet=DeviceAdapter.decode(decoder,packet);
        if(packet==null)return;
        int[] ticks=FitnessData.rrTicks(packet);
        if(ticks.length>0){
            long now=System.currentTimeMillis();
            GymStore.disk.execute(()->save(ticks,now));
        }else if(H10Wear.contact(packet)==H10Wear.Contact.OFF){
            GymStore.disk.execute(()->{if(beats!=null)beats.disconnected();});
        }
        var value=FitnessData.heartRate(packet);
        latest=value==null?null:new WorkoutPulse(source,value,SystemClock.elapsedRealtime());
        arm();
    }
}
