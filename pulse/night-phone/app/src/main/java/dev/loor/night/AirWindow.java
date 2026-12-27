package dev.loor.night;

import java.time.*;

/** One local bedtime window, including nights when daylight saving changes. */
final class AirWindow {
    final long night, start, stop, next;
    AirWindow(ZonedDateTime now) {
        LocalDate day=now.toLocalDate();
        if(now.getHour()<9)day=day.minusDays(1);
        ZoneId zone=now.getZone();
        night=day.toEpochDay();
        start=day.atTime(22,0).atZone(zone).toInstant().toEpochMilli();
        stop=day.plusDays(1).atTime(9,0).atZone(zone).toInstant().toEpochMilli();
        next=day.plusDays(1).atTime(22,0).atZone(zone).toInstant().toEpochMilli();
    }
    boolean inside(long now){return start<=now && now<stop;}
    boolean eligible(long now,long skipped){return inside(now)&&night!=skipped;}
    long boundary(long now,long skipped){
        if(now<start)return start;
        return eligible(now,skipped)?stop:next;
    }
}
