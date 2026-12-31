package dev.loor.pulse;

import static dev.loor.pulse.SleepPosition.*;
import static dev.loor.pulse.SleepPosition.Pose.*;

/** Synthetic poses and trajectories only, no device or captured readings. */
public final class SleepPositionChecks {
    static Direction tilt(double angle){
        double r=Math.toRadians(angle);
        return Direction.of(Math.sin(r),0,Math.cos(r));
    }
    static Profile profile(){
        Profile p=new Profile();
        p.set(LEFT,0,tilt(0));p.set(BACK,0,tilt(90));p.set(RIGHT,0,tilt(180));
        return p;
    }
    static void profiles(){
        Profile p=profile();
        assert p.ready()&&p.count(FRONT)==0;
        assert p.conflict(LEFT,1,tilt(4))==LEFT;
        assert p.conflict(BACK,1,tilt(25))==LEFT;
        assert p.conflict(LEFT,0,tilt(5))==null;
        assert p.score(tilt(-32),0).pose()==UNKNOWN;
        p.set(LEFT,1,tilt(-32));
        p.set(LEFT,2,tilt(18));
        p.set(LEFT,3,tilt(40));
        assert p.count(LEFT)==4&&p.score(tilt(-32),0).strong();
        // Two good LEFT matches are not competing labels.
        Match same=p.score(tilt(9),.02);
        assert same.pose()==LEFT&&same.strong();
        assert p.score(tilt(65),0).pose()==UNKNOWN;
        assert !p.score(tilt(70),.24).strong();
        assert p.score(tilt(90),0).score()==100;
        assert p.score(tilt(90),.30).score()<100;
        assert p.score(null,0).pose()==UNKNOWN;
        p.set(FRONT,0,tilt(-90));
        assert p.score(tilt(-90),0).pose()==FRONT;
        p.set(LEFT,0,null);
        assert p.ready()&&p.count(LEFT)==3;
        p.set(RIGHT,0,null);
        assert !p.ready()&&!p.score(tilt(90),0).strong();
    }
    static void sample(Window w,long ms,double angle,double g){
        Direction d=tilt(angle);
        w.add(ms,(float)(g*d.x()),0,(float)(g*d.z()));
    }
    static final class Session {
        long t;
        SleepPosition s=new SleepPosition(0);
        Profile p=profile();
        Mode mode=Mode.CUES;
        int vibrations,previews;
        boolean worn=true,charging=false,fresh=true;
        void step(double from,double to,boolean dynamic){
            Window w=new Window();
            for(int i=0;i<50;i++,t+=100){
                double fraction=Math.min(1,Math.max(0,(i-10)/20.0));
                sample(w,t,from+(to-from)*fraction,9.81+(dynamic&&i>10&&i<30?Math.sin(i*.5):0));
            }
            boolean due=s.observe(p,w,worn);
            switch(s.action(due,mode,fresh,charging,t)){
                case PREVIEW -> previews++;
                case VIBRATE -> vibrations++;
                default -> {}
            }
        }
        void hold(double angle,int seconds){
            for(int i=0;i<seconds;i+=5)step(angle,angle,false);
        }
        void roll(){hold(0,600);step(0,90,true);}
    }
    public static void main(String[] args){
        if(!SleepPositionChecks.class.desiredAssertionStatus())throw new AssertionError();
        profiles();
        Window w=new Window();
        for(int i=0;i<50;i++)sample(w,i*100,0,9.81);
        assert w.ready()&&profile().score(w.direction(),w.scatter()).strong();
        sample(w,6100,0,9.81);
        assert w.gap&&!w.ready()&&w.direction()==null;
        w.clear();
        for(int i=0;i<50;i++)w.add(i*100,0,2f*(i%2),9.81f);
        assert w.ready()&&w.direction()==null;
        w.add(5200,Float.NaN,0,0);
        assert w.gap&&w.direction()==null;

        Session a=new Session();
        a.hold(0,60);a.step(0,90,true);a.hold(90,530);
        assert a.vibrations==0;
        a.hold(90,10);
        assert a.vibrations==1 && a.s.turns==1;
        a.hold(90,895);assert a.vibrations==1;
        a.hold(90,5);assert a.vibrations==2;
        a.hold(90,3600);assert a.vibrations==4;
        Session b=new Session();
        b.mode=Mode.LEARN;b.roll();b.hold(90,175);
        assert b.previews==0;
        b.hold(90,5);
        assert b.previews==1 && b.vibrations==0;
        b.step(90,0,true);b.hold(0,1200);
        assert b.previews==1&&b.s.turns==2&&b.s.pose==LEFT;
        Session arm=new Session();
        arm.hold(0,610);arm.hold(90,240); // abrupt flip
        arm.step(90,180,false);arm.hold(180,250); // rotation with no impulse
        assert arm.vibrations==0&&arm.s.rejected==2;
        Session left=new Session();
        left.p.set(LEFT,1,tilt(-65));left.hold(0,610);
        left.step(0,-65,true);left.hold(-65,500);
        assert left.s.pose==LEFT&&left.s.turns==0&&left.vibrations==0;
        Session brief=new Session();
        brief.roll();brief.hold(90,10);brief.step(90,0,true);brief.hold(0,400);
        assert brief.s.turns==0&&brief.vibrations==0;
        for(int test=0;test<7;test++){
            Session c=new Session();
            c.roll();c.hold(90,100);
            switch(test){
                case 0 -> c.t+=3000;
                case 1 -> c.worn=false;
                case 2 -> c.charging=true;
                case 3 -> c.fresh=false;
                case 4 -> c.s.paused=true;
                case 5 -> c.mode=Mode.OFF;
                case 6 -> c.hold(60,5);
            }
            c.hold(90,300);
            assert c.vibrations==0&&c.s.attempts==0:test;
        }
        System.out.println("Multiple poses, ambiguity, motion, turn confirmation, learning, timing and suppression passed");
    }
}
