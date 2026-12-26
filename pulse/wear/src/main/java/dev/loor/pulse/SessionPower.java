package dev.loor.pulse;

/** Main-thread cache for the session guard only. Diagnostic samples always read hardware. */
final class SessionPower {
    private long refreshAt;
    private int level=-1;
    private boolean charging;
    private int lastLevel=-1,lastPlug=-1,lastStatus=-1,lastScale=-1;

    void batteryChanged(int percent,int scale,int plug,int status){
        // Temperature and voltage broadcasts alone need no new binder queries.
        if(lastLevel!=percent || lastScale!=scale || lastPlug!=plug || lastStatus!=status) invalidate();
        lastLevel=percent; lastScale=scale; lastPlug=plug; lastStatus=status;
    }
    void invalidate(){refreshAt=0;}
    boolean due(long now){return now>=refreshAt || level<=17 || level>100;}
    void update(long now,int capacity,boolean plugged){
        level=capacity;
        charging=plugged;
        refreshAt=now+30000L;
    }
    boolean low(){return level>=0 && level<=15;}
    boolean charging(){return charging;}
}
