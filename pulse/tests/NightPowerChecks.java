package dev.loor.pulse;

import static dev.loor.pulse.NightPower.*;

public final class NightPowerChecks {
    private static NightPower trend(int level,int points,long remaining){
        NightPower policy=new NightPower(0);
        for(int i=0;i<=30;i++)policy.sample(i*MINUTE,level-i*points/30,false,remaining);
        return policy;
    }
    public static void main(String[] args){
        if(!NightPowerChecks.class.desiredAssertionStatus())throw new AssertionError("Use -ea");
        var normal=trend(95,3,7*HOUR);
        assert !normal.hourly() && normal.request(HALF_HOUR,false);
        assert normal.minutesToReserve()==770;
        var late=trend(73,3,11*HOUR);
        assert late.hourly() && !late.request(HALF_HOUR,false);
        assert late.request(HOUR,false);
        var fast=trend(98,7,HOUR);
        assert fast.hourly() && !fast.request(HALF_HOUR,false);
        for(int i=31;i<=60;i++)fast.sample(i*MINUTE,91-(i-30)*3/30,false,HOUR);
        assert !fast.hourly() && fast.request(HOUR,false);
        fast.requested();
        fast.completed(true);
        assert fast.report(4000).contains("High drain") && fast.report(4000).contains("1 upload deferred");
        var failed=trend(90,2,2*HOUR);
        for(long t=HALF_HOUR;t<=HOUR;t+=HALF_HOUR){
            assert failed.request(t,false);
            for(int i=0;i<3;i++){failed.requested();failed.failedAttempt();}
            failed.completed(false);
        }
        for(long t=HOUR+HALF_HOUR;t<3*HOUR;t+=HALF_HOUR)assert !failed.request(t,false);
        assert failed.report(15000).contains("6 failed");
        assert failed.request(3*HOUR,false);
        failed.completed(true);
        assert failed.request(3*HOUR+HALF_HOUR,false);
        var low=trend(32,2,HOUR);
        assert low.localOnly() && !low.request(HALF_HOUR,false);
        assert low.request(HALF_HOUR,true); // queue needs room
        low.completed(false);
        low.sample(HALF_HOUR+MINUTE,29,true,HOUR);
        assert !low.localOnly() && low.request(HALF_HOUR+MINUTE,false);
        assert low.minutesToReserve()==-1;
        var jitter=new NightPower(0);
        for(int i=0;i<30;i++)jitter.sample(i*(MINUTE+150),95-i/5,false,HOUR);
        assert jitter.hourly();
        jitter.sample(30*MINUTE,-1,false,HOUR);
        assert !jitter.hourly() && jitter.minutesToReserve()==-1;
        jitter.sample(31*MINUTE,94,false,HOUR);
        jitter.sample(85*MINUTE,70,false,HOUR);
        assert !jitter.hourly();
        System.out.println("Normal, late wake, fast drain, retry backoff, pressure, charging and gauge gaps passed");
    }
}
