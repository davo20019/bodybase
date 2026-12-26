package dev.loor.night;

import java.io.IOException;

/**
 * Map the Pixel's elapsed time onto the paired Mac's time for one check.
 * The Mac creates the signed ticket between send and receive. With no
 * assumption about network symmetry, its midpoint error is bounded by
 * half the round trip (plus millisecond rounding). Excludes TLS setup.
 */
final class CheckClock {
    static final long MAX_ROUND_TRIP_MS=500;
    static final int ATTEMPTS=3;
    static final class Slow extends IOException {}
    final String target;
    private final long issued,midpoint,received;

    CheckClock(String action,String ticket,long before,long after)throws IOException{
        if(!action.matches("check/[a-f0-9]{32}")||ticket==null||
            !ticket.matches("workoutpulse://night-v1/"+action+"/[0-9]{13}/[a-f0-9]{64}"))throw new IOException();
        if(before<0||after<before||after-before>MAX_ROUND_TRIP_MS)throw new Slow();
        target=ticket;
        issued=Long.parseLong(ticket.split("/")[5]);
        if(issued<=1500000000000L||issued>=4000000000000L)throw new IOException();
        midpoint=before+(after-before)/2;
        received=after;
    }
    long epochAt(long elapsed)throws Slow{
        // Do not dispatch an old ticket after a stalled UI or a suspended phone.
        if(elapsed<received||elapsed-midpoint>3000)throw new Slow();
        return issued+(elapsed-midpoint);
    }
}
