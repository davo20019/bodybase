package dev.loor.night;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;

/** Discovery hints select a protocol. The matching service must also exist after connection. */
enum PulseOximeter {
    STANDARD(DeviceProfile.get("plx").name(),false),
    WELLUE(DeviceProfile.get("o2ring").name(),true);

    final String label;
    final boolean recordings;
    PulseOximeter(String label,boolean recordings){this.label=label;this.recordings=recordings;}
    static final DeviceProfile DEVICE=DeviceProfile.get("plx");
    static final UUID PLX=DEVICE.service();
    static final UUID SPOT=DEVICE.extra();
    static final UUID CONTINUOUS=DEVICE.data();

    static PulseOximeter identify(String name,boolean plx,boolean oxyII,boolean wellue){
        if(plx&&!oxyII)return STANDARD;
        return O2Ring.candidate(name,oxyII,wellue)?WELLUE:null;
    }

    record Reading(double oxygen,double pulse,int battery){}
    private static final Reading WAITING=new Reading(0,0,-1);

    // Bluetooth SIG Pulse Oximeter Service 1.0.1 §§3.1–3.2. Only show the normal pair.
    // Never classify stored, simulated or questionable measurements as live.
    static Reading measurement(byte[] packet,boolean spot){
        if(packet.length<5)return WAITING;
        ByteBuffer b=ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
        int flags=b.get()&255;
        if((flags&0xe0)!=0)return WAITING;
        int extra=spot?((flags&1)!=0?7:0):4*Integer.bitCount(flags&3);
        boolean status=(flags&(spot?2:4))!=0,sensor=(flags&(spot?4:8))!=0,index=(flags&(spot?8:16))!=0;
        if(packet.length!=5+extra+(status?2:0)+(sensor?3:0)+(index?2:0))return WAITING;
        double oxygen=number(b),pulse=number(b);
        b.position(5+extra);
        if(status&&(b.getShort()&0xfe60)!=0)return WAITING;
        if(sensor&&(b.getShort()!=0||b.get()!=0))return WAITING;
        return new Reading(oxygen>0&&oxygen<=100?oxygen:0,pulse>0&&pulse<=300?pulse:0,-1);
    }
    private static double number(ByteBuffer b){
        short value=b.getShort();
        int mantissa=(value<<20)>>20;
        return mantissa<=0||mantissa>=2046?0:mantissa*Math.pow(10,value>>12);
    }
}
