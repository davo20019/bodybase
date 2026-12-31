package dev.loor.night;

import static dev.loor.night.FormMotion.*;

public class FormMotionChecks {
    static long now;
    static Frame upright(double bend,double spread,double lift){
        double angle=Math.toRadians(bend);
        return new Frame(new Point(0,0),new Point(0,100),new Point(0,200),
            new Point(100*Math.sin(angle),200+100*Math.cos(angle)),
            new Point(100*Math.sin(angle)+spread,200+100*Math.cos(angle)),new Point(0,-lift));
    }
    static Frame bridge(double bend){
        double radians=Math.toRadians(bend);
        var k=new Point(100+100*Math.cos(radians),-100*Math.sin(radians));
        return new Frame(new Point(0,0),new Point(100,0),k,new Point(k.x()+55,k.y()+85),null,null);
    }
    static void hold(FormMotion m,Frame f){
        for(int i=0;i<8;i++)m.frame(now+=60,f);
    }
    static FormMotion exercise(Frame start,Frame peak,Move expected){
        var m=new FormMotion();
        hold(m,start);hold(m,peak);hold(m,null);hold(m,start);
        assert m.reps==0;
        hold(m,peak);now+=1200;hold(m,start);
        assert m.reps==0;
        for(int i=1;i<=5;i++){
            hold(m,start);hold(m,peak);hold(m,start);
            assert m.detected==expected:m.detected;
            assert m.reps==i:m.reps;
        }
        return m;
    }
    public static void main(String[] args){
        var standing=upright(0,0,-70);
        var m=exercise(standing,upright(100,0,-70),Move.SQUAT);
        assert m.detected.fits("chair_squat")&&!m.detected.fits("press");
        hold(m,upright(24,0,-70));hold(m,standing);
        assert m.reps==5;
        hold(m,upright(70,0,-70));hold(m,standing);
        assert m.reps==6 && m.cue.contains("Less knee");
        exercise(upright(0,0,0),upright(95,0,0),Move.SQUAT);
        exercise(upright(0,125,-70),upright(95,125,-70),Move.SPLIT);
        exercise(upright(0,0,0),upright(0,0,105),Move.PRESS);
        exercise(bridge(50),bridge(8),Move.BRIDGE);
    }
}
