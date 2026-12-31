package dev.loor.night;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.Context;
import android.os.Build;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** One foreground GATT session. Only the worker waits, never the Bluetooth callback thread. */
@SuppressLint("MissingPermission")
final class OximeterLink extends BluetoothGattCallback implements O2Ring.Link,AutoCloseable {
    private static final UUID CCCD=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private enum Step { CONNECT, MTU, SERVICES, SUBSCRIBE, WRITE, FAILED }
    private final ArrayBlockingQueue<Step> steps=new ArrayBlockingQueue<>(8);
    private final ArrayBlockingQueue<byte[]> packets=new ArrayBlockingQueue<>(64);
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic write;
    private volatile UUID input;
    private volatile boolean failed;

    static void track(LiveOximeter window,Context context,BluetoothDevice device){
        var manager=context.getSystemService(BluetoothManager.class);
        window.connecting(()->{
            try{return manager.getConnectionState(device,BluetoothProfile.GATT)==BluetoothProfile.STATE_CONNECTED;}
            catch(RuntimeException unavailable){return false;}
        });
    }
    private void fail(){
        failed=true;
        steps.offer(Step.FAILED);
        packets.offer(new byte[0]);
    }
    private void signal(Step step,int status){
        if(status!=BluetoothGatt.GATT_SUCCESS||!steps.offer(step))fail();
    }
    @Override public void onConnectionStateChange(BluetoothGatt g,int status,int state){
        if(state==BluetoothProfile.STATE_CONNECTED)signal(Step.CONNECT,status);
        else if(status!=0||state==BluetoothProfile.STATE_DISCONNECTED)fail();
    }
    @Override public void onMtuChanged(BluetoothGatt g,int mtu,int status){
        if(mtu<247)fail();else signal(Step.MTU,status);
    }
    @Override public void onServicesDiscovered(BluetoothGatt g,int status){signal(Step.SERVICES,status);}
    @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){
        if(CCCD.equals(d.getUuid()))signal(Step.SUBSCRIBE,status);
    }
    @Override public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status){
        if(O2Ring.WRITE.equals(c.getUuid()))signal(Step.WRITE,status);
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value){
        if(c.getUuid().equals(input)&&(value==null||!packets.offer(value.clone())))fail();
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){
        onCharacteristicChanged(g,c,c.getValue());
    }
    private void waitFor(boolean accepted,Step step)throws Exception{
        if(!accepted||failed||steps.poll(12,TimeUnit.SECONDS)!=step||failed)throw lost();
    }
    private static IOException lost(){
        return new IOException("Oximeter unavailable. Keep it awake and nearby, then retry.");
    }
    private DeviceAdapter decoder=DeviceAdapter.standard();
    private boolean spot;
    void open(Context context,BluetoothDevice device,PulseOximeter profile)throws Exception{
        gatt=device.connectGatt(context,false,this,BluetoothDevice.TRANSPORT_LE);
        waitFor(gatt!=null,Step.CONNECT);
        if(profile==PulseOximeter.WELLUE)waitFor(gatt.requestMtu(517),Step.MTU);
        waitFor(gatt.discoverServices(),Step.SERVICES);
        if(profile==PulseOximeter.STANDARD){
            var endpoint=DeviceEndpoint.find(gatt,"plx");
            spot=endpoint==null;
            if(spot){
                var plx=gatt.getService(PulseOximeter.PLX);
                if(plx==null)throw new IOException("Pulse Oximeter Service missing. Choose another device.");
                decoder=DeviceAdapter.standard();
                subscribe(plx.getCharacteristic(PulseOximeter.SPOT),true);
            }else{
                decoder=endpoint.profile().decoder().get();
                subscribe(endpoint.data(),false);
            }
            return;
        }
        BluetoothGattService service=gatt.getService(O2Ring.SERVICE);
        if(service==null)throw new IOException("Sync service missing. Take the ring off, let the countdown finish and scan again.");
        write=service.getCharacteristic(O2Ring.WRITE);
        var notify=service.getCharacteristic(O2Ring.NOTIFY);
        if(write==null||notify==null||(write.getProperties()&BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)==0||
            (notify.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)==0)throw O2Ring.invalid();
        subscribe(notify,false);
    }
    private void subscribe(BluetoothGattCharacteristic notify,boolean indicate)throws Exception{
        int property=indicate?BluetoothGattCharacteristic.PROPERTY_INDICATE:BluetoothGattCharacteristic.PROPERTY_NOTIFY;
        if(notify==null||(notify.getProperties()&property)==0)
            throw new IOException("This device doesn’t offer a supported measurement.");
        input=notify.getUuid();
        var descriptor=notify.getDescriptor(CCCD);
        if(descriptor==null||!gatt.setCharacteristicNotification(notify,true))throw lost();
        byte[] enable=indicate?BluetoothGattDescriptor.ENABLE_INDICATION_VALUE:BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        boolean started;
        if(Build.VERSION.SDK_INT>=33)started=gatt.writeDescriptor(descriptor,enable)==BluetoothStatusCodes.SUCCESS;
        else started=descriptor.setValue(enable)&&gatt.writeDescriptor(descriptor);
        waitFor(started,Step.SUBSCRIBE);
    }
    PulseOximeter.Reading measurement()throws Exception{
        byte[] value=packets.poll(8,TimeUnit.SECONDS);
        if(failed)throw lost();
        value=DeviceAdapter.decode(decoder,value);
        return value==null?null:PulseOximeter.measurement(value,spot);
    }
    @Override public void send(byte[] bytes)throws Exception{
        if(Thread.interrupted())throw new InterruptedException();
        if(failed)throw lost();
        int mode=BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        boolean started;
        if(Build.VERSION.SDK_INT>=33)started=gatt.writeCharacteristic(write,bytes,mode)==BluetoothStatusCodes.SUCCESS;
        else{
            write.setWriteType(mode);
            started=write.setValue(bytes)&&gatt.writeCharacteristic(write);
        }
        waitFor(started,Step.WRITE);
    }
    @Override public byte[] receive()throws Exception{
        byte[] value=packets.poll(7,TimeUnit.SECONDS);
        if(failed||value==null||value.length==0)throw lost();
        return value;
    }
    @Override public void close(){
        if(gatt!=null){
            try{gatt.disconnect();}finally{gatt.close();}
        }
    }
}
