package dev.loor.pulse;

// Only constructed in Samsung builds. Fail closed if a new call site omits its guard.
final class NightBeats {
    int good,seen,errors,skinGood,skinSeen,skinErrors,ppgSeen,ppgGood,ppgErrors;
    NightBeats(android.content.Context owner,BeatSink sink,boolean intervals,boolean temperature){
        throw new UnsupportedOperationException("Samsung SDK required");
    }
    void startOptical(){throw new UnsupportedOperationException();}
    void connect(){throw new UnsupportedOperationException();}
    void end(long until,Runnable complete){complete.run();}
    void stop(){}
}
