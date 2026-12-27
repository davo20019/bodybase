package dev.loor.pulse;

import java.util.Arrays;

public final class WatchChecks {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
    public static void main(String[] args) {
        Approval<String> peers = new Approval<>();
        check(peers.subscribe("A") && peers.waiting());
        peers.approve(peers.request());
        check(peers.sharing() && !peers.subscribe("B"));
        peers.disconnect("B");
        check(peers.sharing());
        peers.disconnect("A");
        check(!peers.sharing() && !peers.waiting());
        check(peers.subscribe(new String("A")) && peers.sharing());
        peers.disconnect("A");
        check(peers.subscribe("B") && peers.changed() && !peers.sharing());
        long stale = peers.request();
        peers.disconnect("B");
        peers.subscribe("C");
        peers.approve(stale);
        check(!peers.sharing());
        peers.approve(peers.request());
        check(peers.sharing());
        peers.end();
        check(peers.subscribe("C") && !peers.sharing());
        Signal signal = new Signal();
        check(signal.current(0)==0);
        check(signal.record(77,3,1000));
        check(!signal.record(92,3,990));
        check(Arrays.equals(signal.packet(1500),new byte[]{0,77}));
        check(signal.current(6000)==0);
        signal.record(260,3,7000);
        check(Arrays.equals(signal.packet(7100),new byte[]{1,4,1}));
        signal.record(72,0,7200);
        check(signal.current(7400)==0);
        signal.record(75,-1,7400);
        check(signal.current(7400)==0);
        signal.record(Float.NaN,2,7500);
        check(signal.current(7600)==0);
        System.out.println("Session approval, reconnects, address changes, packet formats, stale and invalid samples passed");
    }
}
