package dev.loor.pulse;

import java.util.List;

public final class NightBatchChecks {
    public static void main(String[] args){
        if(!NightBatchChecks.class.desiredAssertionStatus())throw new AssertionError("Use -ea");
        assert NightBatch.enabled(true,false,false);
        assert !NightBatch.enabled(false,false,false);
        assert !NightBatch.enabled(true,true,false);
        assert !NightBatch.enabled(true,false,true);
        assert NightBatch.supported(true,0,true);
        assert !NightBatch.supported(false,1000,true);
        assert !NightBatch.supported(true,0,false);
        assert NightBatch.supported(true,10,false);
        assert !NightBatch.watchdogDue(false,300000);
        assert NightBatch.watchdogDue(false,540000);
        assert !NightBatch.watchdogDue(true,540000);
        assert NightBatch.watchdogDue(true,900000);
        NightPower power=new NightPower(0);
        assert NightPower.receiptDeadline(10000,120000,600000)==120000;
        assert NightPower.receiptDeadline(110000,120000,600000)==155000;
        assert NightPower.receiptDeadline(590000,595000,600000)==600000;
        assert power.deferBulk(true,false);
        assert !power.deferBulk(false,false);
        assert !power.deferBulk(true,true);
        power.sample(0,78,true,NightPower.HOUR);
        assert !power.deferBulk(true,false);
        assert NightBatch.DRAIN_MS>NightBatch.NORMAL_US/1000;
        assert NightBatch.SHORT_US<5_000_000; // Signal.current freshness

        for(int flags=0;flags<16;flags++){
            NightBatch policy=new NightBatch();
            policy.registered(true,true,(flags&1)!=0);
            policy.registered((flags&2)!=0,(flags&4)!=0,false);
            if((flags&8)!=0)policy.requireAwake(); // SDK or registration fallback
            assert !policy.maySleep(0,true);
            policy.motionDelivered(100);
            assert !policy.maySleep(101,false); // display, disk, network, stop
            assert policy.maySleep(102,true)==(flags==7);
            assert !policy.maySleep(3200,true);
            policy.motionDelivered(3300);
            assert !policy.maySleep(3300,true);
        }
        NightBatch late=new NightBatch();
        late.registered(true,true,true);
        late.motionDelivered(0);
        late.motionDelivered(3100);
        assert !late.maySleep(3100,true);

        // Index 2 was unavailable. An unrelated or duplicate completion must
        // never replace a pending sensor. The SDK can finish in either order.
        for(int order=0;order<3;order++){
            var drain=new NightBatch.Drain(5_000_000_000L,List.of(0,1,3),order!=0);
            if(order==1)drain.sdkDone();
            drain.flushed(3);
            drain.flushed(3);
            drain.flushed(2);
            drain.flushed(0);
            assert !drain.ready();
            assert drain.accepts(1);
            assert drain.accepts(drain.cutoff);
            assert !drain.accepts(drain.cutoff+1);
            drain.flushed(1);
            assert drain.ready()==(order!=2);
            drain.sdkDone();
            assert drain.ready();
        }
        long stop=2_000_000_000L;
        var drain=new NightBatch.Drain(stop,List.of(0,4),true);
        var tail=new NightBatch.RawTail();
        tail.before(stop-30_000_000);
        tail.after(stop+10_000_000);
        drain.sdkDone();
        assert !drain.onlyRawUnconfirmed(4,tail);
        drain.flushed(0);
        assert drain.onlyRawUnconfirmed(4,tail);
        assert !drain.onlyRawUnconfirmed(0,tail);
        assert !new NightBatch.Drain(stop,List.of(4),true).onlyRawUnconfirmed(4,tail);
        tail.before(stop-10_000_000); // out of order during drain
        assert !drain.onlyRawUnconfirmed(4,tail);
        var gap=new NightBatch.RawTail();
        gap.before(stop-30_000_000);
        assert !drain.onlyRawUnconfirmed(4,gap);
        gap.after(stop+50_000_000); // a missing frame
        assert !drain.onlyRawUnconfirmed(4,gap);
        var noStart=new NightBatch.RawTail();
        noStart.after(stop+1);
        assert !drain.onlyRawUnconfirmed(4,noStart);
        System.out.println("Night batch eligibility, stop coverage and independent flushes passed");
    }
}
