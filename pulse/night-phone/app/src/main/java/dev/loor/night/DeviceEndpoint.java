package dev.loor.night;

import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.os.ParcelUuid;
import java.util.List;

/** The scan, compatibility screen and every reconnect use the same registry. */
record DeviceEndpoint(DeviceProfile profile,BluetoothGattCharacteristic data){
    static boolean advertised(List<ParcelUuid> services,boolean heart){
        if(services!=null)for(var d:DeviceRegistry.ALL)
            if(d.isWorkout()&&heart==d.kind().equals("heart_rate")&&
               services.contains(new ParcelUuid(d.service())))return true;
        return false;
    }

    private static BluetoothGattCharacteristic notification(BluetoothGatt g,DeviceProfile d){
        var service=g.getService(d.service());
        var data=service==null?null:service.getCharacteristic(d.data());
        return data!=null&&(data.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)!=0?data:null;
    }

    static DeviceEndpoint find(BluetoothGatt g,String kind){
        var d=DeviceProfile.resolve(kind,item->notification(g,item)!=null);
        return d==null?null:new DeviceEndpoint(d,notification(g,d));
    }
}
