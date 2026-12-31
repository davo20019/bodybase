package dev.loor.brand;

import java.util.ArrayList;
import static dev.loor.brand.PulseWindow.*;

public final class PulseWindowChecks {
    public static void main(String[] args){
        long now=1_900_000_000_000L,first=start(now);
        assert first%MINUTE==0&&now-first<DAY&&now-first>=DAY-MINUTE;
        assert time(now,10_000_000_000L,1_000_000_000L)==now-9000;
        assert time(now,10,11)==-1&&time(now,11,0)==-1;
        assert bpm(Float.NaN,3)==0&&bpm(90,0)==0&&bpm(76.6f,2)==77;
        var points=new ArrayList<Point>();
        for(long at=first;at<=now;at+=MINUTE)points.add(new Point(at,132));
        String packet=encode(points);
        assert points.size()==1440&&decode(packet,now).equals(points);
        assert decode(packet,now+MINUTE).size()==1439;
        String one=encode(points.subList(0,1));
        for(String bad:new String[]{one+one,"",one.strip(),one.replace("132","-88"),
                one.replace("132","333"),(now+2*MINUTE)+",71\n","a".repeat(27001)}){
            try{decode(bad,now);throw new AssertionError("Invalid batch accepted");}
            catch(IllegalArgumentException expected){}
        }
        System.out.println("Direct wrist pulse timestamps, quality, replay and payload checks passed");
    }
}
