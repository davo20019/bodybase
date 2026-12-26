package dev.loor.night;
import java.time.*;
import java.util.*;

final class SyncWindow {
    final long start,end;
    SyncWindow(long start,long end){this.start=start;this.end=end;}
    static LocalDate completed(ZonedDateTime now){
        return now.getHour()<12?now.toLocalDate().minusDays(1):now.toLocalDate();
    }
    static List<SyncWindow> recent(ZonedDateTime now,LocalDate first){
        List<SyncWindow> result=new ArrayList<>();
        LocalDate wake=now.toLocalDate().plusDays(now.getHour()>=18?1:0);
        for(int i=0;i<3 && !wake.isBefore(first);i++,wake=wake.minusDays(1)){
            long start=wake.minusDays(1).atTime(18,0).atZone(now.getZone()).toInstant().toEpochMilli();
            long end=Math.min(now.toInstant().toEpochMilli(),wake.atTime(12,0).atZone(now.getZone()).toInstant().toEpochMilli());
            if(end>start)result.add(new SyncWindow(start,end));
        }
        return result;
    }
}
