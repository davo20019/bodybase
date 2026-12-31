package dev.loor.night;

import java.nio.*;
import java.util.*;

/** Standard FTMS data characteristics only. Values stay in integer wire units until import. */
final class FitnessData {
    static UUID id(String n){return UUID.fromString("0000"+n+"-0000-1000-8000-00805f9b34fb");}
    static final Set<String> MACHINES;
    static final Map<String,String> NAMES;
    static {
        var machines=new LinkedHashSet<String>();
        var names=new LinkedHashMap<String,String>();
        for(var d:DeviceRegistry.ALL)if(d.isWorkout()&&d.id().equals(d.kind())){
            names.put(d.kind(),d.name());
            if(!d.kind().equals("heart_rate"))machines.add(d.kind());
        }
        MACHINES=Collections.unmodifiableSet(machines);
        NAMES=Collections.unmodifiableMap(names);
    }
    static final long WINDOW=48*60*60*1000L;
    static final int ONCE=0, TWO_DAYS=1, ALWAYS=2;
    /** The owner's training unit. Recorded samples always stay in the machine's own km/h. */
    static volatile boolean miles;
    static float speed(int wire){return wire/100f*(miles?.621371f:1f);}
    static String speedUnit(){return miles?"mph":"km/h";}
    static boolean remembered(int mode,long last,long now){
        return mode==ALWAYS || mode==TWO_DAYS && last>0 && last<=now && now-last<WINDOW;
    }

    static Integer heartRate(byte[] packet){
        if(packet==null||packet.length<2||(packet[0]&6)==4)return null;
        int value=packet[1]&255;
        if((packet[0]&1)!=0){
            if(packet.length<3)return null;
            value|=(packet[2]&255)<<8;
        }
        return value>=20&&value<=250?value:null;
    }

    /** Bluetooth Heart Rate Measurement (2A37). Oldest first, 1/1024 second ticks.
     * Never substitute 60/BPM for missing intervals. Reject truncated batches. */
    static int[] rrTicks(byte[] packet){
        if(packet==null||packet.length<2||(packet[0]&16)==0||(packet[0]&6)==4)return new int[0];
        int start=2+(packet[0]&1)+((packet[0]&8)!=0?2:0);
        int length=packet.length-start;
        if(length<2||length%2!=0||length>512)return new int[0];
        int[] ticks=new int[length/2];
        for(int i=0;i<ticks.length;i++){
            int k=start+2*i;
            ticks[i]=(packet[k]&255)|((packet[k+1]&255)<<8);
            if(ticks[i]==0)return new int[0];
        }
        return ticks;
    }

    static final class Sample {
        byte[] vendor;
        Integer speed,cadence,power,resistance,incline,pulse,distance,energy,rate;
        boolean moving(String kind){
            if(kind.equals("bike")&&cadence!=null)return cadence>0;
            if(kind.equals("rower"))return rate!=null&&rate>0;
            return speed!=null&&speed>0||rate!=null&&rate>0;
        }
        String row(long time){
            String base=Arrays.toString(new Object[]{time,speed,cadence,power,resistance,incline,pulse,distance,energy,rate});
            if(vendor==null)return base;
            StringBuilder text=new StringBuilder(base.substring(0,base.length()-1)).append(",\"");
            for(byte b:vendor)text.append(Character.forDigit((b&255)>>4,16)).append(Character.forDigit(b&15,16));
            return text.append("\"]").toString();
        }
        String compact(String kind){
            var values=new ArrayList<String>();
            if(kind.equals("bike")&&power!=null)values.add(power+" W");
            if(cadence!=null)values.add(Math.round(cadence/2f)+" rpm");
            if(rate!=null)values.add(Math.round(rate/2f)+" spm");
            if(values.size()<2&&speed!=null)values.add(String.format(Locale.US,"%.1f %s",speed(speed),speedUnit()));
            if(values.size()<2&&incline!=null)values.add(String.format(Locale.US,"%.1f%%",incline/10.0));
            return String.join(" / ",values);
        }
        String machineMetrics(String kind){
            var values=new ArrayList<String>();
            if(speed!=null)values.add(String.format(Locale.getDefault(),"%.1f %s",speed(speed),speedUnit()));
            if(power!=null)values.add(power+" W");
            if(cadence!=null)values.add(Math.round(cadence/2f)+" rpm");
            if(rate!=null)values.add(Math.round(rate/2f)+(kind.equals("rower")?" strokes/min":" steps/min"));
            if(incline!=null)values.add(String.format(Locale.getDefault(),"%.1f%% grade",incline/10.0));
            return String.join("  ·  ",values);
        }
    }

    // Optional fields, in flag order. Skip unneeded fields without losing alignment.
    private static final Map<String,int[]> WIDTHS=Map.of(
        "bike",new int[]{0,2,2,2,3,2,2,2,5,1,1,2,2},
        "treadmill",new int[]{0,2,3,4,4,2,2,5,1,1,2,2,4},
        "rower",new int[]{0,1,3,2,2,2,2,2,5,1,1,2,2},
        "elliptical",new int[]{0,2,3,4,2,4,4,2,2,2,5,1,1,2,2,0});
    private final String kind;
    private Sample partial;
    private long fragment;
    FitnessData(String kind){this.kind=kind;}
    private static int u16(ByteBuffer b){return Short.toUnsignedInt(b.getShort());}
    private static int u8(ByteBuffer b){return Byte.toUnsignedInt(b.get());}
    private boolean variable(int bit){
        return switch(kind){
            case "bike" -> bit==5;
            case "treadmill" -> bit==5||bit==6;
            default -> bit==7;
        };
    }
    Sample feed(byte[] packet,long now){
        Sample s=partial!=null&&now-fragment<=2000?partial:new Sample();
        partial=null;
        if(packet==null)return null;
        try{
            var b=ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
            boolean cross=kind.equals("elliptical"),row=kind.equals("rower"),bike=kind.equals("bike");
            int flags=u16(b)|(cross?u8(b)<<16:0);
            int[] widths=WIDTHS.get(kind);
            if((flags>>widths.length)!=0)return null;
            if((flags&1)==0){
                if(row){s.rate=u8(b);u16(b);}else s.speed=u16(b);
            }
            int length=0,variants=0;
            for(int i=1;i<widths.length;i++)if((flags&(1<<i))!=0){
                length+=widths[i];if(variable(i))variants++;
            }
            boolean compact=variants>0&&b.remaining()==length-variants;
            if(!compact&&b.remaining()!=length)return null;
            int energy=cross?10:kind.equals("treadmill")?7:8;
            for(int bit=1;bit<widths.length;bit++){
                if((flags&(1<<bit))==0)continue;
                int width=widths[bit]-(compact&&variable(bit)?1:0),next=b.position()+width;
                if(bit==(bike?4:2))s.distance=u16(b)+(u8(b)<<16);
                else if(bit==energy){int v=u16(b);s.energy=v==65535?null:v;}
                else if(bit==energy+1){int v=u8(b);s.pulse=v==0?null:v;}
                else if(bike&&bit==2)s.cadence=u16(b);
                else if(row&&bit==3){
                    int pace=u16(b);
                    if(pace>=3&&pace<65535)s.speed=Math.round(180000f/pace);
                }else if(cross&&bit==3){int v=u16(b);s.rate=v==65535?null:2*v;}
                else if(cross&&bit==6||kind.equals("treadmill")&&bit==3){
                    int v=b.getShort();s.incline=v==32767?null:v;
                }else if(variable(bit)&&!kind.equals("treadmill"))s.resistance=width==1?u8(b):(int)b.getShort();
                else if(bit==(bike?6:row?5:cross?8:12)){
                    if(width==4)u16(b);
                    int v=b.getShort();s.power=v==32767?null:v;
                }
                b.position(next);
            }
            if((flags&1)!=0){partial=s;fragment=now;return null;}
            return s;
        }catch(BufferUnderflowException|IllegalArgumentException e){return null;}
    }
}
