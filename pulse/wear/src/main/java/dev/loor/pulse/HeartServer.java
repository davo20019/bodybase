package dev.loor.pulse;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;

import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import java.util.Arrays;
import java.util.UUID;
import static android.bluetooth.BluetoothGatt.*;
import static android.bluetooth.BluetoothGattDescriptor.*;

/** Single BLE client, all mutable state owned by the main looper. */
@SuppressLint("MissingPermission") // The foreground activity obtains CONNECT and ADVERTISE.
final class HeartServer extends BluetoothGattServerCallback {
    private static UUID id(String n) {
        return UUID.fromString("0000" + n + "-0000-1000-8000-00805f9b34fb");
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothGattCharacteristic measurement = new BluetoothGattCharacteristic(
        id("2a37"), BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0);
    private final BluetoothGattDescriptor cccd = new BluetoothGattDescriptor(
        id("2902"), PERMISSION_READ | PERMISSION_WRITE);
    private final PulseService owner;
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser advertiser;
    final Approval<BluetoothDevice> peers = new Approval<>();
    private boolean advertising, busy;
    private int failures;

    HeartServer(PulseService owner) { this.owner = owner; }

    void open() {
        BluetoothManager manager = owner.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) { owner.fail("Turn on Bluetooth"); return; }
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) { owner.fail("Bluetooth unavailable · Try again"); return; }
        server = manager.openGattServer(owner, this);
        BluetoothGattService service = new BluetoothGattService(id("180d"), BluetoothGattService.SERVICE_TYPE_PRIMARY);
        measurement.addDescriptor(cccd);
        service.addCharacteristic(measurement);
        if (server == null || !server.addService(service)) owner.fail("Bluetooth service failed");
    }

    private void dispatch(Runnable action) {
        main.post(() -> {
            if (server == null) return;
            try { action.run(); }
            catch (RuntimeException e) { owner.fail("Check Bluetooth access"); }
        });
    }

    @Override public void onServiceAdded(int status, BluetoothGattService service) {
        dispatch(() -> {
            if (status != GATT_SUCCESS) { owner.fail("Restart Bluetooth and retry"); return; }
            AdvertiseSettings settings = new AdvertiseSettings.Builder().setConnectable(true)
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW).build();
            AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(id("180d"))).build();
            AdvertiseData name = new AdvertiseData.Builder().setIncludeDeviceName(true).build();
            advertiser.startAdvertising(settings, data, name, callback);
        });
    }

    private final AdvertiseCallback callback = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings settings) {
            dispatch(() -> { advertising = true; owner.refresh(); });
        }
        @Override public void onStartFailure(int code) {
            dispatch(() -> owner.fail(code == ADVERTISE_FAILED_DATA_TOO_LARGE
                ? "Shorten watch name" : "Restart Bluetooth and retry"));
        }
    };

    private void disconnected(BluetoothDevice device) {
        peers.disconnect(device);
        busy = false;
        failures = 0;
        owner.refresh();
    }

    @Override public void onConnectionStateChange(BluetoothDevice device, int status, int state) {
        dispatch(() -> {
            if (device.equals(peers.current()) && state == BluetoothProfile.STATE_DISCONNECTED) disconnected(device);
        });
    }

    @Override public void onDescriptorReadRequest(BluetoothDevice device, int request, int offset,
                                                   BluetoothGattDescriptor d) {
        dispatch(() -> {
            byte[] value = device.equals(peers.current()) ? ENABLE_NOTIFICATION_VALUE : DISABLE_NOTIFICATION_VALUE;
            if (!cccd.getUuid().equals(d.getUuid()) || offset < 0 || offset > value.length)
                server.sendResponse(device, request, GATT_INVALID_OFFSET, offset, null);
            else server.sendResponse(device, request, GATT_SUCCESS, offset,
                    Arrays.copyOfRange(value, offset, value.length));
        });
    }

    @Override public void onDescriptorWriteRequest(BluetoothDevice device, int request, BluetoothGattDescriptor d,
            boolean prepared, boolean respond, int offset, byte[] value) {
        dispatch(() -> {
            int status = GATT_SUCCESS;
            if (prepared || !cccd.getUuid().equals(d.getUuid())) status = GATT_REQUEST_NOT_SUPPORTED;
            else if (offset != 0) status = GATT_INVALID_OFFSET;
            else if (Arrays.equals(value, ENABLE_NOTIFICATION_VALUE)) {
                if (!peers.subscribe(device)) status = GATT_INSUFFICIENT_AUTHORIZATION;
                else owner.refresh();
            } else if (Arrays.equals(value, DISABLE_NOTIFICATION_VALUE)) {
                if (device.equals(peers.current())) disconnected(device);
            } else status = GATT_REQUEST_NOT_SUPPORTED;
            if (respond) server.sendResponse(device, request, status, offset, null);
        });
    }

    boolean waiting() { return peers.waiting(); }
    boolean sharing() { return peers.sharing(); }
    boolean ready() { return advertising; }
    String identity(){
        BluetoothDevice device=peers.current();
        if(device==null)return "Unknown device";
        String address=device.getAddress();
        try{
            String name=device.getName();
            if(name!=null&&!name.isBlank()){
                name=name.replaceAll("[\\p{Cc}\\p{Cf}]","").trim();
                if(name.length()>16)name=name.substring(0,15)+"…";
                return name+"\n"+address;
            }
        }catch(SecurityException ignored){}
        return address;
    }
    void decline(long request){
        var rejected=peers.decline(request);
        if(rejected==null)return;
        busy=false;
        failures=0;
        owner.refresh();
        try{server.cancelConnection(rejected);}catch(SecurityException ignored){}
    }
    void approve(long request) { peers.approve(request); owner.refresh(); }

    // Send empty measurements while awaiting consent so the Mac won't time out.
    void emit(byte[] packet) {
        BluetoothDevice subscriber = peers.current();
        if (subscriber == null || server == null) return;
        if (failures++ >= 8) {
            disconnected(subscriber);
            server.cancelConnection(subscriber);
            return;
        }
        if (!busy) busy = server.notifyCharacteristicChanged(subscriber, measurement, false,
            sharing() ? packet : new byte[]{0, 0}) == BluetoothStatusCodes.SUCCESS;
    }

    @Override public void onNotificationSent(BluetoothDevice device, int status) {
        dispatch(() -> {
            if (!device.equals(peers.current())) return;
            busy = false;
            if (status == GATT_SUCCESS) {
                failures = 0;
                if (sharing()) owner.delivered();
            }
        });
    }

    void close() {
        peers.end();
        BluetoothGattServer old = server;
        server = null;
        try { if (advertiser != null) advertiser.stopAdvertising(callback); }
        catch (RuntimeException ignored) {}
        try { if (old != null) old.close(); }
        catch (RuntimeException ignored) {}
        main.removeCallbacksAndMessages(null);
    }
}
