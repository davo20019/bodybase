package dev.loor.night;
import java.time.*;
import java.util.*;
public final class NightWindowChecks {
    static void check(boolean ok) {if(!ok) throw new AssertionError();}
    public static void main(String[] args){
        ZoneId zone=ZoneId.of("America/New_York");
        ZonedDateTime midnight=ZonedDateTime.of(2026,12,26,0,10,0,0,zone);
        LocalDate first=SyncWindow.completed(midnight);
        check(first.equals(LocalDate.of(2026,12,25)));
        List<SyncWindow> now=SyncWindow.recent(midnight,first);
        check(now.size()==2 && now.get(0).end==midnight.toInstant().toEpochMilli());
        check(now.get(1).end-now.get(1).start==18*3600000);
        check(SyncWindow.recent(midnight.plusDays(4),first).size()==3);
        check(SyncWindow.recent(midnight.plusHours(15),first).size()==2);
        for(int[] spec:new int[][]{{3,14,17},{11,7,19}}){
            ZonedDateTime noon=ZonedDateTime.of(2027,spec[0],spec[1],12,0,0,0,zone);
            SyncWindow w=SyncWindow.recent(noon,first).get(0);
            check(w.end-w.start==spec[2]*3600000);
        }
        System.out.println("Midnight, delayed windows, opt-in cutoff and daylight saving checks passed");
    }
}
