package dev.loor.brand;

import java.util.ArrayList;
import java.util.List;

/** One real wrist sample per UTC minute. Keep the sensor timestamp, even after offline sync. */
public final class PulseWindow {
    public static final long MINUTE=60000L, DAY=1440*MINUTE;
    public record Point(long at,int bpm) {}
    public static long start(long now){return now-now%MINUTE-DAY+MINUTE;}
    public static long time(long now,long elapsedNanos,long sensorNanos){
        if(sensorNanos<=0||sensorNanos>elapsedNanos||elapsedNanos-sensorNanos>DAY*1000000L)return -1;
        return now-(elapsedNanos-sensorNanos)/1000000L;
    }
    public static int bpm(float value,int accuracy){
        return accuracy>0&&Float.isFinite(value)&&value>=1&&value<=300?Math.round(value):0;
    }
    public static String encode(List<Point> points){
        var out=new StringBuilder();
        for(Point p:points)out.append(p.at()).append(',').append(p.bpm()).append('\n');
        return out.toString();
    }
    public static List<Point> decode(String body,long now){
        if(body.isEmpty()||body.length()>27000||!body.endsWith("\n"))throw new IllegalArgumentException();
        var result=new ArrayList<Point>();
        long previous=-1;
        for(String row:body.substring(0,body.length()-1).split("\n",-1)){
            if(row.length()<15||row.length()>17||row.charAt(13)!=',')throw new IllegalArgumentException();
            long at=Long.parseLong(row.substring(0,13));
            int bpm=Integer.parseInt(row.substring(14));
            if(bpm<1||bpm>300||at/MINUTE<=previous||at>now+MINUTE||at<now-DAY-MINUTE)
                throw new IllegalArgumentException();
            previous=at/MINUTE;
            if(at>=start(now))result.add(new Point(at,bpm));
        }
        return result;
    }
}
