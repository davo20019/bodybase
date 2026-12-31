package dev.loor.pulse;

/** Only packet headers carry lead status. Ignore the -1 placeholders between headers. */
final class EcgContact {
    static final long WINDOW=29000, WAIT=12000, STABLE=200;
    private long since=-1,last=-1;
    private boolean started;
    private int captured;
    boolean accept(long at,int flag){
        if(flag<0)return false;
        if(flag!=0||last<0||at<last||at-last>100)since=-1;
        last=at;
        if(flag!=0)return false;
        if(since<0)since=at;
        if(started){captured++;return false;}
        if(at-since<STABLE)return false;
        started=true;
        captured=1;
        return true;
    }
    boolean started(){return started;}
    // Ten samples per packet at 500 Hz. Require at least ten seconds with contact.
    boolean enough(){return captured>=500;}
    static boolean validRequest(String key,long issued,long current,long now){
        return key!=null&&key.matches("[0-9a-f]{32}")&&issued==current&&now-issued>=-45000&&now-issued<120000;
    }
}
