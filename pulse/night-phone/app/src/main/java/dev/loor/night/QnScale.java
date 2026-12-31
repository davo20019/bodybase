package dev.loor.night;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.Locale;

/** Live FFF0 protocol adapted from github.com/ronnnnnnnnnnnnn/renpho-escs20m.
 * Copyright (c) 2026 Ron. See assets/notices/renpho-escs20m-MIT.txt. */
final class QnScale {
    private final int display;
    private int battery=-1;
    private boolean unitSent, initiated, guestSent, done;

    QnScale(int display){
        if(display!=1 && display!=2)throw new IllegalArgumentException();
        this.display=display;
    }
    static boolean candidate(String name,String address,byte[] manufacturer){
        if(manufacturer!=null && manufacturer.length>=11){
            boolean echo=true;
            for(int i=0;i<6;i++){
                if((manufacturer[10-i]&255)!=Integer.parseInt(address.substring(i*3,i*3+2),16))echo=false;
            }
            if(echo)return true;
        }
        String label=name==null?"":name.toLowerCase(Locale.ROOT);
        return DeviceProfile.get("qn_scale").matchesPrefix(label)||label.equals("es-cs20m");
    }
    private static byte checksum(byte[] b){
        byte sum=0;
        for(int i=0;i<b.length-1;i++)sum+=b[i];
        return sum;
    }
    private static byte[] checked(byte[] b){b[b.length-1]=checksum(b);return b;}
    private boolean valid(byte[] b){
        return !done && b!=null && b.length>=4 && b.length==(b[1]&255) && b[2]==-1 && checksum(b)==b[b.length-1];
    }
    // Closed list of solicited replies. In particular, never send 0x22:
    // retrieving the offline history also removes it from the device.
    byte[] reply(byte[] b,long now){
        if(!valid(b))return null;
        if(b[0]==0x12 && b.length>=15 && b.length<=20 && !unitSent){
            unitSent=true;
            return checked(new byte[]{0x13,9,-1,(byte)display,0x10,0,0,0,0});
        }
        if(b[0]==0x14 && b.length==11 && !initiated){
            initiated=true;
            return checked(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte)0x20).put((byte)8).put((byte)-1).putInt((int)(now/1000-946656000L)).array());
        }
        if(b[0]==0x21 && b.length>=5 && b.length<=7 && !guestSent){
            // Extended flavor only. FE FF EE is the ephemeral guest sentinel.
            // No real profile, algorithm 0 disables composition calculations.
            guestSent=true;
            if(b.length==6&&(b[4]&255)<=100)battery=b[4]&255;
            return checked(new byte[]{(byte)0xa0,13,2,-2,-1,(byte)0xee,0,0,0,0,0,2,0});
        }
        return null;
    }
    int finalWeight(byte[] b){
        if(!valid(b)||b[0]!=0x10)return 0;
        int index;
        if(b.length==11 && b[5]==1)index=3;
        else if((b.length==14||b.length==15)&&b[4]==2)index=5;
        else return 0;
        // The wire value is always hundredths of a kilogram, even on lb displays.
        int value=((b[index]&255)<<8)|(b[index+1]&255);
        if(value<=0||value>18000)return 0;
        done=true;
        return value;
    }
    // Compare integer hundredths of a kg regardless of the scale's display unit.
    static final int QUIET_LIMIT=1000;
    enum Action { ACCEPT, REVIEW, QUIET }
    static Action action(int last,int current,boolean requireReview){
        if(last==0)return Action.REVIEW;
        int delta=Math.abs(current-last);
        if(delta>QUIET_LIMIT)return Action.QUIET;
        return requireReview||delta>300?Action.REVIEW:Action.ACCEPT;
    }
    int battery(){return battery;}
    static boolean encoded(String address,byte[] m){
        return address.startsWith("FF:05:00:")||(m!=null&&m.length>=2&&m[0]==12&&m[1]==119);
    }
    static String hex(byte[] b){
        StringBuilder out=new StringBuilder();
        for(byte v:b)out.append("0123456789abcdef".charAt((v&255)>>4)).append("0123456789abcdef".charAt(v&15));
        return out.toString();
    }
    record Reading(long at,int weight,String frame,boolean encoded,int battery,String firmware){
        Reading(long at,int weight){this(at,weight,null,false,-1,null);}
        String signal(){
            if(frame==null)return "Weight only";
            if(encoded)return "Encoded resistance · raw frame retained";
            int start=frame.length()==22?12:14;
            int a=Integer.parseInt(frame.substring(start,start+4),16);
            int b=Integer.parseInt(frame.substring(start+4,start+8),16);
            String first=a>0&&a<65535?a+" Ω":"";
            String second=b>0&&b<65535?b+" Ω":"";
            if(first.isEmpty()&&second.isEmpty())return "No resistance received";
            return "Resistance  ·  "+first+(!first.isEmpty()&&!second.isEmpty()?" / ":"")+second;
        }
        String kg(){return BigDecimal.valueOf(weight,2).toPlainString();}
        byte[] payload(){
            if(frame!=null){
                if(firmware!=null&&!firmware.matches("[A-Za-z0-9._ +()/-]{1,40}"))throw new IllegalArgumentException();
                return ("{\"kind\":\"scale-v1\",\"at\":"+at+",\"kg\":"+kg()+",\"source\":\"RENPHO ES-CS20M\","+
                    "\"frame\":\""+frame+"\",\"encoded\":"+encoded+",\"battery_pct\":"+(battery<0?"null":battery)+
                    ",\"firmware\":"+(firmware==null?"null":"\""+firmware+"\"")+"}").getBytes(StandardCharsets.UTF_8);
            }
            return ("{\"kind\":\"weight-v1\",\"at\":"+at+",\"kg\":"+kg()+",\"source\":\"RENPHO ES-CS20M\"}")
                .getBytes(StandardCharsets.UTF_8);
        }
    }
}
