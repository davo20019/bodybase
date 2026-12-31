package dev.loor.pulse;

import java.time.*;

/** Local calendar boundaries follow the watch across DST and timezone changes. */
record NightWindow(long start,long fallback,long morning,long end,long next){
    // Covers a 10 PM start through noon even when the clocks fall back.
    static final long MAX_MS=15*3600000L;
    static NightWindow at(ZonedDateTime now){
        var day=now.toLocalDate();
        if(now.getHour()<22)day=day.minusDays(1);
        var z=now.getZone();
        var tomorrow=day.plusDays(1);
        return new NightWindow(day.atTime(22,0).atZone(z).toInstant().toEpochMilli(),
            day.atTime(23,0).atZone(z).toInstant().toEpochMilli(),
            tomorrow.atTime(6,0).atZone(z).toInstant().toEpochMilli(),
            tomorrow.atTime(12,0).atZone(z).toInstant().toEpochMilli(),
            tomorrow.atTime(22,0).atZone(z).toInstant().toEpochMilli());
    }
    boolean open(long t){return t>=start&&t<end;}
    boolean canStart(long t){return open(t)&&t<morning;}
    boolean manage(long now,boolean enabled,boolean night,boolean trial,boolean syncing){
        return enabled && night && !trial && !syncing && canStart(now);
    }
    boolean wakeTime(long now){return now>=morning && now<end;}
    long alarm(long now,boolean handled){
        if(!handled&&canStart(now)){
            long check=now+900000L;
            if(now<fallback)return Math.min(check,fallback);
            if(check<morning)return check;
        }
        return next;
    }
}
