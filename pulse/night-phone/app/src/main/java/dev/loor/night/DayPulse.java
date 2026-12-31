package dev.loor.night;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Fixed elapsed minutes, even across a time zone or daylight-saving change.
 * A sample credits its minute only. Never expand a record's interval. */
final class DayPulse {
    static final long MINUTE=60_000, HOUR=60*MINUTE, DAY=24*HOUR;
    static final int MINUTES=1440;
    final long start,end;
    final int[] hours=new int[24];
    private final int[] sums=new int[MINUTES],counts=new int[MINUTES];
    private final boolean[] present=new boolean[MINUTES];
    int covered,latestBpm,low,high;
    long latest,asOf;

    DayPulse(long end){
        this.end=end;asOf=end;
        start=end-DAY;
    }
    void add(long time,long bpm){
        if(time<start||time>=end||bpm<1||bpm>300)return;
        int minute=(int)((time-start)/MINUTE);
        if(covered==0||time>latest){latest=time;latestBpm=(int)bpm;}
        if(covered==0||bpm<low)low=(int)bpm;
        if(bpm>high)high=(int)bpm;
        sums[minute]+=(int)bpm;counts[minute]++;
        if(!present[minute]){
            present[minute]=true;
            hours[minute/60]++;
            covered++;
        }
    }
    /** The minute's average, or 0 when nothing was recorded then. */
    int bpm(int minute){
        return minute<0||minute>=MINUTES||counts[minute]==0?0:Math.round(sums[minute]/(float)counts[minute]);
    }
    boolean stale(){return covered==0||asOf-latest>=2*HOUR;}
    String percent(){
        int rounded=Math.round(covered*100f/MINUTES);
        if(covered>0&&rounded==0)return "<1%";
        if(covered<MINUTES&&rounded==100)return ">99%";
        return rounded+"%";
    }
    record Gap(long start,long end){
        int minutes(){return (int)((end-start)/MINUTE);}
    }
    List<Gap> gaps(){
        var gaps=new ArrayList<Gap>();
        int i=0;
        while(i<MINUTES){
            if(present[i]){i++;continue;}
            int first=i++;
            while(i<MINUTES&&!present[i])i++;
            gaps.add(new Gap(start+first*MINUTE,start+i*MINUTE));
        }
        gaps.sort(Comparator.comparingInt(Gap::minutes).reversed().thenComparing(Gap::start,Comparator.reverseOrder()));
        return gaps;
    }
}
