package dev.loor.pulse;

/** Main thread. Limit Wi-Fi discovery and failed connections, never a busy transfer. */
final class NightRetry {
    private static final long JOIN_MS=15_000;
    private static final long[] OFFSETS={0,40_000,99_000};
    private long started,joinUntil,retryAt;
    private int attempt,failures;

    void begin(long now){
        started=now;
        attempt=0;
        opened(now);
    }
    private void opened(long now){
        retryAt=0;
        failures=0;
        // Give a slow access point the whole remaining time on the last try.
        joinUntil=attempt==OFFSETS.length-1 ? Long.MAX_VALUE : now+JOIN_MS;
    }
    void progress(){failures=0;}
    void failed(){failures++;}
    boolean shouldPause(long now,boolean hasNetwork){
        return failures>=2 || (!hasNetwork && now>=joinUntil);
    }
    void pause(long now,long deadline){
        retryAt=0;
        // Skip slots already spent on a slow transfer. Allow time for a fresh join.
        while(++attempt<OFFSETS.length){
            long next=started+OFFSETS[attempt];
            if(next>now+5_000 && next+5_000<deadline){
                retryAt=next;
                break;
            }
        }
    }
    boolean pending(){return retryAt!=0;}
    boolean resume(long now,long deadline){
        if(!pending() || now<retryAt)return false;
        retryAt=0;
        if(now>=deadline)return false;
        opened(now);
        return true;
    }
    void cancel(){retryAt=0;}
}
