package dev.loor.night;

import java.nio.*;
import java.util.*;

/** Standard FTMS data characteristics only. Values stay in integer wire units until import. */
final class FitnessData {
    static UUID id(String n){return UUID.fromString("0000"+n+"-0000-1000-8000-00805f9b34fb");}
    static final UUID SERVICE=id("1826");
    static final Map<String,UUID> DATA=Map.of("bike",id("2ad2"),"treadmill",id("2acd"),
        "rower",id("2ad1"),"elliptical",id("2ace"));
    static final Map<String,String> NAMES=Map.of("bike","Indoor bike","treadmill","Treadmill",
        "rower","Rowing machine","elliptical","Elliptical","heart_rate","Heart rate sensor");
    static final long WINDOW=48*60*60*1000L;
    static final int ONCE=0, TWO_DAYS=1, ALWAYS=2;
    static boolean remembered(int mode,long last,long now){
        return mode==ALWAYS || mode==TWO_DAYS && last>0 && last<=now && now-last<WINDOW;
    }

    static final class Sample {
        Integer speed,cadence,power,resistance,incline,pulse,distance,energy,rate;
        boolean moving(String kind){
            if(kind.equals("bike")&&cadence!=null)return cadence>0;
            if(kind.equals("rower"))return rate!=null&&rate>0;
            return speed!=null&&speed>0||rate!=null&&rate>0;
        }
        String row(long time){
            return Arrays.toString(new Object[]{time,speed,cadence,power,resistance,incline,pulse,distance,energy,rate});
        }
        String metrics(String kind){
            var values=new ArrayList<String>();
            if(speed!=null)values.add(String.format(Locale.getDefault(),"%.1f km/h",speed/100.0));
            if(power!=null)values.add(power+" W");
            if(cadence!=null)values.add(Math.round(cadence/2f)+" rpm");
            if(rate!=null)values.add(Math.round(rate/2f)+(kind.equals("rower")?" strokes/min":" steps/min"));
            if(pulse!=null)values.add(pulse+" bpm");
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
