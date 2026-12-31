package dev.loor.pulse;

import java.util.BitSet;

/** Delivery deadlines only. Sampling periods and sample timestamps never change. */
final class NightBatch {
    static final int NORMAL_US=5_000_000, SHORT_US=1_800_000;
    static final long DRAIN_MS=NORMAL_US/1000+1500;
    private boolean safe=true;
    private long lastMotion=-1;
    private boolean clock;

    static boolean enabled(boolean night,boolean trial,boolean measuring){
        return night && !trial && !measuring;
    }

    // On-change wake sensors with no FIFO wake immediately. A non-wake FIFO
    // can overwrite events during suspend even with a short requested latency.
    static boolean supported(boolean wakes,int capacity,boolean onChange){
        return wakes && (capacity>0 || onChange);
    }
    static boolean watchdogDue(boolean temperature,long silentMs){
        return silentMs>=(temperature?900000L:540000L);
    }
    void requireAwake(){safe=false;}
    void registered(boolean wake,boolean buffered,boolean motionClock){
        if(!wake || !buffered)safe=false;
        if(motionClock)clock=true;
    }
    void motionDelivered(long now){
        if(lastMotion>=0 && now-lastMotion>3000)safe=false;
        lastMotion=now;
    }
    boolean eligible(){return safe && clock && lastMotion>=0;}
    boolean maySleep(long now,boolean idle){
        if(lastMotion>=0 && now-lastMotion>3000)safe=false;
        return idle && eligible();
    }

    // Some Samsung watches omit the flush callback for their 25 Hz raw
    // stream. Only accept an ordered, single-frame interval across stop.
    // Keep listening for the entire timeout, even after seeing this evidence.
    static final class RawTail {
        private long previous=-1, following=-1;
        private boolean ordered=true;
        void before(long ns){
            if(following!=-1 || ns<=previous)ordered=false;
            previous=ns;
        }
        void after(long ns){
            if(following==-1)following=ns;
        }
        boolean spans(long stop){
            return ordered && previous>=0 && previous<=stop && following>stop
                && following-previous<=50_000_000L;
        }
    }

    /** A sensor may flush before another delivers its final batch. Keep accepting
     * those samples by event time, independently of callback order. */
    static final class Drain {
        final long cutoff;
        private final BitSet pending=new BitSet();
        private boolean sdk;
        Drain(long cutoff,Iterable<Integer> streams,boolean sdk){
            this.cutoff=cutoff;
            for(int i:streams)pending.set(i);
            this.sdk=sdk;
        }
        boolean accepts(long timestamp){return timestamp<=cutoff;}
        void flushed(int index){pending.clear(index);}
        void sdkDone(){sdk=false;}
        int missing(){return pending.cardinality()+(sdk?1:0);}
        boolean onlyRawUnconfirmed(int index,RawTail tail){
            return index>=0 && !sdk && pending.cardinality()==1 && pending.get(index)
                && tail.spans(cutoff);
        }
        String pendingStreams(){return pending.toString()+(sdk?" + SDK":"");}
        boolean ready(){return pending.isEmpty() && !sdk;}
    }
}
