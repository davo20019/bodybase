package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** An ephemeral display frame on the existing authenticated pulse connection. */
record WorkoutScreen(String machine,int elapsed,String phase,String metrics,long received){
    static final String PROTOCOL="bodyreadout-workout-v2";
    static long offset(long sent,long received,long receiverTime){
        long trip=received-sent;
        long diff=receiverTime-(sent+trip/2);
        return trip>=0&&trip<=1500&&diff>=-45000&&diff<=45000?diff:0;
    }
    static WorkoutScreen read(InputStream in,long now)throws IOException{
        int size=in.read();
        if(size<=0||size>96)throw new IOException();
        byte[] payload=new byte[size];
        new DataInputStream(in).readFully(payload);
        String[] fields=new String(payload,StandardCharsets.US_ASCII).split("[|]",-1);
        if(fields.length!=4||!fields[1].matches("[0-9]{1,5}")||
           !fields[2].matches("Recording|Paused|Reconnecting|Recovery")||
           !fields[3].matches("[0-9./ %a-zW-]{0,40}"))return null;
        String name=switch(fields[0]){
            case "bike" -> "Indoor bike";
            case "rower" -> "Rowing";
            case "treadmill" -> "Treadmill";
            case "elliptical" -> "Elliptical";
            default -> null;
        };
        int seconds=Integer.parseInt(fields[1]);
        return name==null||seconds>43200?null:new WorkoutScreen(name,seconds,fields[2],fields[3],now);
    }
    String status(long now,boolean connected){
        return connected&&now-received<=5000?phase:"Reconnecting";
    }
    long seconds(long now,boolean connected){
        return elapsed+("Recording".equals(status(now,connected))?Math.max(0,now-received)/1000:0);
    }
    String metric(long now,boolean connected,int index){
        if(!"Recording".equals(status(now,connected))||metrics.isBlank())return status(now,connected);
        String[] values=metrics.split(" / ",-1);
        return values[Math.floorMod(index,values.length)];
    }
    String detail(long now,boolean connected){
        String state=status(now,connected);
        return state.equals("Recording")&&!metrics.isEmpty()?metrics.replace(" / "," · "):state;
    }
    static String clock(long seconds){
        return seconds<3600?String.format(Locale.US,"%d:%02d",seconds/60,seconds%60):
            String.format(Locale.US,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60);
    }
}
