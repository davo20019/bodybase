package dev.loor.pulse;

import java.util.ArrayDeque;
import java.util.Locale;

/** Main-thread policy for bulk checkpoints only. Never controls sensor delivery. */
final class NightPower {
    static final long MINUTE=60_000L, HALF_HOUR=30*MINUTE, HOUR=2*HALF_HOUR;
    static final int RESERVE=15;
    private record Sample(long at,int level){}
    private final ArrayDeque<Sample> samples=new ArrayDeque<>();
    private final long start;
    private long lastWindow,backoffUntil,firstFast=-1,fastTime,firstSample,lastSample;
    private int first=-1,last=-1,failedWindows,deferred,attempts,windows,failures;
    private double rate=-1;
    private boolean charging,fast,shortfall,wasCharging;

    NightPower(long start){
        this.start=start;
        lastWindow=start;
    }
    void sample(long now,int level,boolean plugged,long remaining){
        charging=plugged;
        if(plugged){
            wasCharging=true;
            backoffUntil=0;
            failedWindows=0;
        }
        if(plugged || level<0 || level>100 || (!samples.isEmpty() &&
                (now-samples.getLast().at()>2*MINUTE || level>samples.getLast().level()))){
            samples.clear();
            rate=-1;
            fast=shortfall=false;
        }
        if(level<0 || level>100)return;
        if(first<0){first=level;firstSample=now;}
        last=level;
        lastSample=now;
        if(plugged)return;
        // Use the existing minute samples. Keep the last point just outside the
        // window, so a delayed tick doesn't turn a short drop into a spike.
        while(samples.size()>1 && samples.getFirst().at()<now-HALF_HOUR){
            Sample old=samples.removeFirst();
            if(samples.getFirst().at()>now-HALF_HOUR){samples.addFirst(old);break;}
        }
        Sample base=samples.peekFirst();
        // Battery ticks can lag the half-hour upload clock by one sample.
        if(base!=null && now-base.at()>=HALF_HOUR-MINUTE){
            rate=(base.level()-level)*(double)HOUR/(now-base.at());
            // Hysteresis avoids toggling on a one-point change in the gauge.
            fast=Math.round(rate)>=(fast?8:10);
            if(fast){
                if(firstFast<0)firstFast=now-start;
                fastTime+=now-samples.getLast().at();
            }
            shortfall=remaining>0 && rate*remaining/HOUR>=level-RESERVE;
        }
        samples.addLast(new Sample(now,level));
    }

    boolean localOnly(){return !charging && last>=0 && last<=30;}
    boolean charging(){return charging;}
    boolean hourly(){return fast || shortfall;}
    long minutesToReserve(){
        return rate>0?Math.max(0,Math.round((last-RESERVE)*60/rate)):-1;
    }
    // A skipped half-hour checkpoint does not postpone the next one. Pressure
    // overrides deferral so a growing queue can still make room for new data.
    static long receiptDeadline(long now,long deadline,long limit){
        return Math.min(limit,Math.max(deadline,now+45000));
    }
    boolean deferBulk(boolean ordinaryNight,boolean pressure){
        return ordinaryNight && !pressure && !charging;
    }
    boolean request(long now,boolean pressure){
        if(!pressure && !charging && (localOnly() || now<backoffUntil ||
                (hourly() && now-lastWindow<HOUR))){
            deferred++;
            return false;
        }
        lastWindow=now;
        windows++;
        return true;
    }
    void requested(){attempts++;}
    void failedAttempt(){failures++;}
    void completed(boolean progress){
        if(progress){
            failedWindows=0;
            backoffUntil=0;
        }else if(++failedWindows>=2){
            backoffUntil=lastWindow+2*HOUR;
        }
    }
    String status(long now){
        if(localOnly())return "Saving locally";
        if(now<backoffUntil)return "Sync paused";
        return hourly()?"Hourly sync":"On watch";
    }
    String summary(long duration){
        long minutes=duration/MINUTE;
        String level=first<0?"Unavailable":first+"% → "+last+"%";
        String used=first<0||wasCharging?"—":Math.max(0,first-last)+"%";
        return "Battery used · "+used+"\n"+minutes/60+" h "+minutes%60+" min\n"+level;
    }
    String report(long wifiMs){
        StringBuilder text=new StringBuilder();
        if(first>=0){
            text.append(first).append("% → ").append(last).append("%");
            if(!wasCharging && lastSample-firstSample>=HALF_HOUR && first>=last)
                text.append(String.format(Locale.US," · %.1f points/h",(first-last)*(double)HOUR/(lastSample-firstSample)));
            text.append('\n');
        }
        if(firstFast>=0)text.append("High drain from +").append(firstFast/MINUTE)
            .append(" min · ").append(fastTime/MINUTE).append(" min flagged\n");
        text.append("Upload link · ").append((wifiMs+999)/1000).append(" s\n")
            .append(attempts).append(attempts==1?" attempt · ":" attempts · ").append(failures).append(" failed\n")
            .append(deferred).append(deferred==1?" upload deferred":" uploads deferred");
        if(deferred>0 && windows>0 && wifiMs>0){
            long estimate=Math.round(wifiMs*(double)deferred/windows/1000);
            text.append("\nEst. ").append(estimate).append(" s of connection requests deferred at this night's average. Later sync still uses power.");
        }
        return text.toString();
    }
}
