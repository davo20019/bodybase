package dev.loor.night;

import java.util.function.Consumer;

/** One connection. Download only finished recordings, independently of live samples. */
final class RingSync {
    enum State { WORN, OFF, FINISHED, UNKNOWN }
    record Sample(PulseOximeter.Reading reading,State state){}
    static State state(int sensor,int run){
        if(sensor==1)return State.WORN;
        if(sensor!=0&&sensor!=2)return State.UNKNOWN;
        return run==3?State.FINISHED:State.OFF;
    }
    // A missing pulse, a sensor error or a Bluetooth timeout is not a removal.
    private long offSince=-1,last=-1;
    boolean ready(State state,long now){
        if(state==State.FINISHED)return true;
        if(state!=State.OFF){offSince=-1;return false;}
        if(offSince<0||now<last||now-last>10000)offSince=now;
        last=now;
        return now-offSince>=15000;
    }

    interface Store { void save(String stamp,byte[] bytes)throws Exception; }
    record Result(int saved,int unfinished){}
    static Result transfer(RingSession ring,Consumer<String> progress,Store store)throws Exception{
        var files=ring.recordings();
        int saved=0,skipped=0;
        for(String stamp:files){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            String title="Recording "+(saved+skipped+1)+" of "+files.size();
            progress.accept(title);
            byte[] data=ring.download(stamp,p->progress.accept(title+" · "+p+"%"));
            if(!O2Ring.finished(data)){skipped++;continue;}
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            store.save(stamp,data);
            saved++;
        }
        return new Result(saved,skipped);
    }
}
