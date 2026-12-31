package dev.loor.pulse;

import dev.loor.brand.PulseWindow;
import java.util.HashSet;
import java.util.List;

/** The rolling database stays authoritative. Receipts only suppress redundant
 * sends for this receiver during this service lifetime. */
final class DayTransfer {
    private static final long MINUTE=PulseWindow.MINUTE;
    private final HashSet<Long> delivered=new HashSet<>();
    private String receiver="";
    private int failures;

    // Main thread. Ignore the normal pacing during the timed radio comparison.
    boolean due(long elapsed,boolean interactive,boolean measuring){
        if(elapsed<15*MINUTE)return false;
        if(measuring)return true;
        int minutes=interactive?15:30;
        if(failures>0)minutes=Math.max(minutes,failures==1?30:60);
        return elapsed>=minutes*MINUTE;
    }
    void result(boolean ok){failures=ok?0:Math.min(2,failures+1);}
    boolean reconnect(long elapsed){return elapsed>=MINUTE;}

    // Serialized upload worker. Track exact stamps so a late point older than
    // the last acknowledgement is never mistaken for an already saved point.
    void select(String cert,List<PulseWindow.Point> points,long now,boolean full){
        select(cert,points,now,full,0);
    }
    void select(String cert,List<PulseWindow.Point> points,long now,boolean full,long shareAfter){
        // Manual full-day sync and radio trials must respect the same consent boundary.
        if(shareAfter>0)points.removeIf(point->point.at()<=shareAfter);
        if(!cert.equals(receiver)){
            delivered.clear();
            receiver=cert;
        }
        long start=PulseWindow.start(now);
        delivered.removeIf(t->t<start || t>now);
        if(!full)points.removeIf(point->delivered.contains(point.at()));
    }
    void confirm(List<PulseWindow.Point> points){
        for(var point:points)delivered.add(point.at());
    }
}
