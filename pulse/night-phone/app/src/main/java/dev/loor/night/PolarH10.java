package dev.loor.night;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;

/** Polar Measurement Data, online_measurement.pdf tables 3-6 and 10. Only H10 raw ECG. */
final class PolarH10 {
    static final DeviceProfile DEVICE=DeviceProfile.get("polar_h10");
    static final int HZ=130;
    static final UUID SERVICE=DEVICE.service();
    static final UUID CONTROL=UUID.fromString("fb005c81-02e7-f387-1cad-8acd2d8df0c8");
    static final UUID DATA=DEVICE.data();

    static boolean matches(String name){
        return name!=null&&(name.equals(DEVICE.name())||name.startsWith(DEVICE.name()+" "));
    }
    static byte[] start(){
        // ECG, a single sample rate, a single resolution (14 bits in a 24-bit container).
        return new byte[]{2,0,0,1,(byte)HZ,0,1,1,14,0};
    }
    static byte[] stop(){return new byte[]{3,0};}
    static int startStatus(byte[] b){
        return b!=null&&b.length>=4&&(b[0]&255)==0xf0&&b[1]==2&&b[2]==0?b[3]&255:-1;
    }
    static EcgRecording.Frame decode(byte[] b){
        if(b==null||b.length<13||b[0]!=0||b[9]!=0||(b.length-10)%3!=0)return null;
        long endNs=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getLong(1);
        int[] uv=new int[(b.length-10)/3];
        for(int i=0,p=10;i<uv.length;i++,p+=3)
            uv[i]=(b[p]&255)|((b[p+1]&255)<<8)|(b[p+2]<<16);
        return new EcgRecording.Frame(endNs,uv);
    }
}
