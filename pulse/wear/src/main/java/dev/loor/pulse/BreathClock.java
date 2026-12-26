package dev.loor.pulse;

/** Both the visible countdown and Mac analysis are anchored to the recorder clock. */
final class BreathClock {
    static final long READY=10000L, MINUTE=60000L, END=READY+2*MINUTE;
    // Only a Pixel-led check has a second visible countdown.
    static boolean keepDisplay(boolean pixelLed,long elapsed){
        return !pixelLed || elapsed<READY;
    }
    static int stage(long elapsed){
        if(elapsed<READY)return 0;
        if(elapsed<READY+MINUTE)return 1;
        return elapsed<END?2:3;
    }
    static int remaining(long elapsed){
        return (int)Math.max(0,(READY+Math.min(2,stage(elapsed))*MINUTE-elapsed+999)/1000);
    }
}
