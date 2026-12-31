package dev.loor.pulse;

import java.util.Map;

public class StrengthMotionChecks {
    static StrengthMotion wave(int n,int period,double amp,boolean vertical){
        var set=new StrengthMotion();
        for(int i=0;i<60+n*period;i++){
            double g=9.81+(i<40||i>=40+n*period?0:amp*Math.sin((i-40)*2*Math.PI/period));
            set.sample(20L*i,vertical?0:g,0,vertical?g:0);
            set.rotate(0,0,0);
        }
        return set;
    }
    public static void main(String[] args){
        for(int duration:new int[]{55,90,140,200}){
            var set=wave(8,duration,1.2,true);
            assert set.reps==8:set.reps;
            assert Math.abs(set.seconds()-duration*.02)<.03;
            assert !set.resting((60+duration*8)*20);
            assert set.resting((60+duration*8)*20+5000);
        }
        assert wave(8,80,.1,true).reps==0;
        var gap=new StrengthMotion();
        for(int i=0;i<120;i++)gap.sample(20*i+(i<70?0:1500),0,0,i<40?9.81:i<70?11:8);
        assert gap.reps==0;
        assert wave(2,90,1.2,true).features()==null;
        var a=wave(5,90,1.2,true).features();
        var b=wave(6,100,1.2,false).features();
        var query=wave(4,93,1.15,true).features();
        assert StrengthMotion.recognize(query,Map.of("row",a))==null;
        assert StrengthMotion.recognize(query,Map.of("row",a,"press",a))==null;
        assert StrengthMotion.recognize(query,Map.of("row",a,"press",b)).equals("row");
        assert StrengthMotion.recognize(wave(4,220,2.7,true).features(),Map.of("row",a,"press",b))==null;
    }
}
