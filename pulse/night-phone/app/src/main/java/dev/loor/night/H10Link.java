package dev.loor.night;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.*;

/** All BLE calls and callbacks run on the recorder's handler, one GATT operation at a time. */
@SuppressLint("MissingPermission")
final class H10Link extends BluetoothGattCallback implements EcgSource {
    @Override public String model(){return "Polar H10";}
    @Override public int sampleRate(){return PolarH10.HZ;}
    private final Handler handler;
    private final Context app;
    private final BluetoothDevice device;
    private final Listener listener;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic control,data,heart;
    private final boolean automatic;
    private boolean subscribing,contactReady,requested,started,closed;
    private int delay=2000;
    private final Runnable timeout=()->retry("No ECG received");
    private final Runnable reconnect=this::connect;

    H10Link(Context app,Handler handler,BluetoothDevice device,Listener listener,boolean automatic){
        this.app=app;
        this.handler=handler;
        this.device=device;
        this.listener=listener;
        this.automatic=automatic;
    }
    @Override public void connect(){
        if(closed)return;
        listener.status(automatic?"Waiting for Polar H10…":"Connecting to Polar H10…");
        try{
            link=device.connectGatt(app,automatic,this,BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK,handler);
            if(link!=null){if(!automatic)arm();return;}
        }catch(SecurityException denied){listener.failed("Bluetooth permission lost");return;}
        catch(RuntimeException ignored){}
        retry("Could not connect");
    }
    private void arm(){
        handler.removeCallbacks(timeout);
        handler.postDelayed(timeout,15000);
    }
    private void release(){
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(reconnect);
        BluetoothGatt old=link;
        link=null;
        control=data=heart=null;
        subscribing=contactReady=started=requested=false;
        if(old!=null)try{old.close();}catch(RuntimeException ignored){}
    }
    private void retry(String reason){
        release();
        if(closed)return;
        listener.status(reason+" · Reconnecting…");
        handler.postDelayed(reconnect,delay);
        delay=Math.min(30000,delay*2);
    }
    @Override public void onConnectionStateChange(BluetoothGatt g,int status,int next){
        if(g!=link||closed)return;
        try{
            if(status==0&&next==BluetoothProfile.STATE_CONNECTED&&g.discoverServices()){arm();return;}
        }catch(RuntimeException ignored){}
        retry("Connection lost");
    }
    @Override public void onServicesDiscovered(BluetoothGatt g,int status){
        if(g!=link||closed)return;
        if(status!=0){retry("Service discovery failed");return;}
        try{
            var service=g.getService(PolarH10.SERVICE);
            if(service==null||(control=service.getCharacteristic(PolarH10.CONTROL))==null||
                    (data=service.getCharacteristic(PolarH10.DATA))==null){
                listener.failed("Polar ECG service unavailable");
                return;
            }
            var profile=DeviceProfile.get("heart_rate");
            var hr=g.getService(profile.service());
            heart=hr==null?null:hr.getCharacteristic(profile.data());
            if(automatic&&heart==null){
                listener.failed("Strap contact unavailable. Try a manual session.");
                return;
            }
            if(g.requestMtu(232))return;
        }catch(RuntimeException ignored){}
        retry("Bluetooth setup failed");
    }
    @Override public void onMtuChanged(BluetoothGatt g,int mtu,int status){
        if(g!=link||closed||control==null||subscribing)return;
        subscribing=true;
        if(status==0&&mtu>=140)subscribe(control);
        else retry("Bluetooth packet size too small");
    }
    @SuppressWarnings("deprecation")
    private void subscribe(BluetoothGattCharacteristic ch){
        try{
            var d=ch.getDescriptor(FitnessData.id("2902"));
            boolean indicate=(ch.getProperties()&BluetoothGattCharacteristic.PROPERTY_INDICATE)!=0;
            byte[] value=indicate?BluetoothGattDescriptor.ENABLE_INDICATION_VALUE:
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
            if(d!=null&&link.setCharacteristicNotification(ch,true)&&(Build.VERSION.SDK_INT>=33?
                link.writeDescriptor(d,value)==BluetoothStatusCodes.SUCCESS:d.setValue(value)&&link.writeDescriptor(d)))return;
        }catch(RuntimeException ignored){}
        if(ch==heart&&!automatic){startEcg();return;}
        retry("Cannot subscribe to ECG");
    }
    @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
        if(g!=link||closed)return;
        if(status==0&&d.getCharacteristic()==control){subscribe(data);return;}
        if(status==0&&d.getCharacteristic()==data){
            if(heart!=null)subscribe(heart);
            else startEcg();
            return;
        }
        if(d.getCharacteristic()==heart&&!automatic){
            contactReady=status==0;
            startEcg();
            return;
        }
        if(status==0&&automatic&&d.getCharacteristic()==heart){
            contactReady=true;
            listener.status("Waiting for strap contact…");
            arm();
            return;
        }
        retry("Could not start ECG");
    }
    private void startEcg(){
        requested=write(PolarH10.start());
        if(requested)arm();
        else retry("Could not start ECG");
    }
    @SuppressWarnings("deprecation")
    private boolean write(byte[] bytes){
        try{
            int type=BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
            if(Build.VERSION.SDK_INT>=33)return link.writeCharacteristic(control,bytes,type)==BluetoothStatusCodes.SUCCESS;
            control.setWriteType(type);
            return control.setValue(bytes)&&link.writeCharacteristic(control);
        }catch(RuntimeException ignored){return false;}
    }
    @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic ch,int status){
        if(g!=link)return;
        if(closed)release();
        else if(status!=0)retry("ECG command failed");
    }
    @Override @SuppressWarnings("deprecation")
    public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch){
        if(Build.VERSION.SDK_INT<33)onCharacteristicChanged(g,ch,ch.getValue());
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic ch,byte[] packet){
        if(g!=link||closed)return;
        if(contactReady&&ch==heart){
            boolean worn=!automatic||listener.contact(H10Wear.contact(packet));
            if(!closed&&started&&worn)listener.intervals(FitnessData.rrTicks(packet));
            if(!closed&&!requested){
                if(worn)startEcg();
                else arm();
            }
            return;
        }
        if(!requested)return;
        if(ch==control){
            int code=PolarH10.startStatus(packet);
            if(code==0)started=true;
            else if(code>=0)listener.failed("H10 declined ECG (code "+code+"). Close other ECG apps and retry.");
        }else if(ch==data&&started&&packet!=null&&packet.length>0&&packet[0]==0){
            var frame=PolarH10.decode(packet);
            if(frame==null){listener.failed("Unsupported or damaged ECG packet");return;}
            delay=2000;
            arm();
            listener.frame(frame);
        }
    }
    @Override public void close(){
        if(closed)return;
        closed=true;
        if(started&&write(PolarH10.stop()))handler.postDelayed(this::release,750);
        else release();
    }
}
