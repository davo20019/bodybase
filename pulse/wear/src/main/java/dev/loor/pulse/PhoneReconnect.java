package dev.loor.pulse;

import android.bluetooth.BluetoothDevice;
import android.content.*;

/** A bond reconnect is a hint to try pending data sooner, never a pairing change. */
public final class PhoneReconnect extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent intent){
        if(!BluetoothDevice.ACTION_ACL_CONNECTED.equals(intent.getAction())
                ||!Look.toPhone(c)||!PhoneRadio.permitted(c))return;
        try{
            var peer=intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice.class);
            if(peer==null||!PhoneRadio.candidate(peer))return;
            var day=DayPulseService.active;
            if(day!=null)day.reconnected();
            RecoveryJob.reconnected(c);
        }catch(RuntimeException ignored){ /* Scheduled retries remain active. */ }
    }
}
