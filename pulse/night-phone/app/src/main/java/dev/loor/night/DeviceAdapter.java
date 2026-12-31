package dev.loor.night;

/** One decoder per connection. Emit a standard packet in wire units or null. */
interface DeviceAdapter {
    byte[] adapt(byte[] notification);

    static DeviceAdapter standard(){return bytes -> bytes;}

    static byte[] decode(DeviceAdapter adapter,byte[] packet){
        if(packet==null||packet.length==0||packet.length>512)return null;
        try{
            byte[] bytes=adapter.adapt(packet);
            return bytes==null||bytes.length==0||bytes.length>512?null:bytes;
        }catch(RuntimeException malformed){return null;}
    }
}
