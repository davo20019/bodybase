package dev.loor.pulse;

/** Preserve Samsung's report times and batch boundaries across recording modes. */
interface BeatSink {
    boolean optical(long stamp,int status,Integer green);
    boolean skin(long stamp,int status,float wrist,float ambient);
    void batch(long first,long last);
    boolean beat(long stamp,StringBuilder row);
}
