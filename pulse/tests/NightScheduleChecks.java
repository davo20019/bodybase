package dev.loor.pulse;
import java.time.*;
public class NightScheduleChecks {
    static ZonedDateTime time(String t){return LocalDateTime.parse(t).atZone(ZoneId.of("America/New_York"));}
    public static void main(String[] args){
        var before=time("2026-12-26T21:59");
        var start=before.plusMinutes(1);
        var win=NightWindow.at(start);
        assert !NightWindow.at(before).open(before.toInstant().toEpochMilli());
        assert NightWindow.at(before).next()==win.start();
        assert win.open(start.toInstant().toEpochMilli());
        assert win.open(win.end()-1)&&!win.open(win.end());
        assert NightWindow.at(start.plusHours(2)).equals(win);
        assert win.alarm(win.start(),false)==win.start()+900000;
        assert win.alarm(win.start(),true)==win.next();
        assert win.alarm(win.end()-10,false)==win.next();
        assert win.end()-win.start()==14*3600000;
        long late=start.plusHours(13).plusMinutes(20).toInstant().toEpochMilli();
        assert win.wakeTime(late) && win.open(late) && !win.canStart(late);
        assert win.end()==start.plusDays(1).withHour(12).toInstant().toEpochMilli();
        var spring=NightWindow.at(time("2027-03-13T23:00"));
        var fall=NightWindow.at(time("2027-11-06T23:00"));
        assert spring.end()-spring.start()==13*3600000;
        assert fall.end()-fall.start()==15*3600000;
        assert NightWindow.MAX_MS>=fall.end()-fall.start();
        assert win.alarm(win.fallback()-200000,false)==win.fallback();
        assert win.alarm(win.morning()-500,false)==win.next();
        assert win.canStart(win.start())&&!win.canStart(win.morning());
        NightMotion cues=new NightMotion();
        for(int i=0;i<75;i++)cues.motion(i*100,0,0,9.81f,false);
        cues.worn=1;cues.lux=2;
        long now=win.start()+900000;
        assert !cues.start(now,win.fallback(),0);
        assert cues.start(now,win.fallback(),win.start());
        cues.lux=100;
        assert !cues.start(now,win.fallback(),win.start());
        assert cues.start(win.fallback(),win.fallback(),0);
        cues.worn=0;
        assert !cues.start(win.fallback(),win.fallback(),0);
        for(int i=0;i<=6000;i++)cues.motion(60000+i*100,i<1800?i%2:0,0,9.81f,true);
        assert !cues.morningDone;
        for(int i=1;i<=6000;i++)cues.motion(660000+i*100,i%2,0,9.81f,true);
        assert cues.morningDone;
        System.out.println("Schedule boundaries and clock changes passed");
    }
}
