package dev.loor.night;

import java.time.Instant;
import java.util.Arrays;
import java.util.Random;

import static dev.loor.night.DayPulse.*;

/** Synthetic elapsed-time windows. Run standalone with java -ea or tools/android_checks.py. */
public final class DayPulseChecks {
    public static void main(String[] args){
        long now=Instant.parse("2031-11-02T09:22:44Z").toEpochMilli();
        var day=new DayPulse(now);
        long start=day.start;
        day.add(start-1,44);day.add(now,55);day.add(now+5,44);
        day.add(start,0);day.add(start,-1);day.add(start,301);
        assert day.covered==0&&day.stale()&&day.percent().equals("0%");
        assert day.gaps().size()==1&&day.gaps().get(0).minutes()==MINUTES;

        day.add(now-2*HOUR,77);day.add(start,84);day.add(start,84);
        day.add(start+MINUTE-1,81);day.add(start+HOUR,63);
        assert day.stale()&&day.covered==3&&day.latestBpm==77;
        assert day.low==63&&day.high==84&&day.hours[0]==1&&day.hours[1]==1;
        assert day.gaps().get(0).equals(new Gap(start+61*MINUTE,now-2*HOUR));
        assert day.gaps().get(1).minutes()==119;
        assert day.gaps().get(2).minutes()==59;
        day.add(now-2*HOUR+1,69);
        assert !day.stale()&&day.covered==3&&day.latestBpm==69;

        var sparse=new DayPulse(now);
        for(int i=0;i<MINUTES;i+=10)sparse.add(start+i*MINUTE,65);
        assert sparse.percent().equals("10%")&&sparse.gaps().size()==144;
        assert sparse.gaps().get(0).end()==now;
        for(int i=0;i<MINUTES-1;i++)sparse.add(start+i*MINUTE,65);
        assert !sparse.percent().equals("100%");
        sparse.add(now-1,72);
        assert sparse.gaps().isEmpty()&&sparse.percent().equals("100%");
        assert Arrays.stream(sparse.hours).allMatch(h->h==60);

        var random=new Random(18);
        for(int t=0;t<100;t++){
            var trial=new DayPulse(now);
            for(int j=0;j<t*50;j++)trial.add(start+random.nextInt((int)DAY),80);
            assert Arrays.stream(trial.hours).sum()==trial.covered;
            assert trial.gaps().stream().mapToInt(Gap::minutes).sum()+trial.covered==MINUTES;
        }
        System.out.println("Day pulse coverage, data gaps and reminder boundaries passed");
    }
}
