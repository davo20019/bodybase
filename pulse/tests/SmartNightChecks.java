package dev.loor.pulse;
import java.io.*;
import java.time.*;
public class SmartNightChecks {
    public static void main(String[] args)throws Exception{
        if(!SmartNightChecks.class.desiredAssertionStatus())throw new AssertionError();
        NightWindow w=NightWindow.at(ZonedDateTime.parse("2026-12-26T23:40-05:00[America/New_York]"));
        assert w.manage(w.start(),true,true,false,false);
        assert w.manage(w.morning()-1,true,true,false,false);
        assert !w.manage(w.start(),false,true,false,false);
        assert !w.manage(w.start(),true,false,false,false);
        assert !w.manage(w.start(),true,true,true,false);
        assert !w.manage(w.start(),true,true,false,true);
        assert !w.manage(w.start()-1,true,true,false,false);
        assert !w.manage(w.morning(),true,true,false,false);
        assert !w.wakeTime(w.morning()-1)&&w.wakeTime(w.morning())&&!w.wakeTime(w.end());
        NightMotion m=new NightMotion();
        m.phoneAwake(0);
        for(int i=0;i<100;i++)m.motion(100*i,0,0,9.8f,true);
        assert !m.awake(10000);
        m.motion(10000,1,0,9.8f,true);
        m.motion(10100,0,0,9.8f,true);
        assert !m.awake(10100);
        m.motion(11000,0,0,9.8f,true);
        m.motion(11100,1,0,9.8f,true);
        assert m.awake(11100);
        m.worn=0;
        assert !m.awake(11100);
        m.worn=1;
        m.motion(130000,0,0,9.8f,true);
        assert !m.awake(130000);
        m.phoneAwake(700000);
        m.motion(700000,0,0,9.8f,true);
        assert !m.awake(700000);
        System.out.println("Watch session boundaries, movement, stale signal and off-wrist checks passed");
        if(args.length==0)return;
        if(NightCommand.verify(args[0],"a".repeat(64),1800000000000L,0)==null)throw new AssertionError();
        if(NightCommand.verify(args[0].replace("/wake/","/stop/"),"a".repeat(64),1800000000000L,0)!=null)throw new AssertionError();
        NightMotion alone=new NightMotion(), assisted=new NightMotion();
        long signal=66*60_000L,stop=-1,unassisted=-1;
        boolean sent=false;
        DataInputStream input=new DataInputStream(new BufferedInputStream(System.in));
        while(true){
            long t;
            try{t=input.readLong();}catch(EOFException e){break;}
            float x=input.readFloat(),y=input.readFloat(),z=input.readFloat();
            alone.motion(t,x,y,z,true);
            assisted.motion(t,x,y,z,true);
            if(!sent && t>=signal){assisted.phoneAwake(t);sent=true;}
            if(stop<0 && assisted.awake(t))stop=t;
            if(unassisted<0 && alone.awake(t))unassisted=t;
        }
        System.out.println("Replay ms from 06:00. Watch only "+unassisted+", simulated 07:00 phone pickup "+stop);
        assert stop>=signal && stop<signal+120000;
    }
}
