package dev.loor.night;

/** One uninterrupted unlocked period. Do not count process suspension or clock jumps. */
final class MorningUse {
    static final long REQUIRED=6*60_000L;
    private long since=-1,last=-1,day=-1;
    private int serial;
    void reset(){since=last=-1;serial++;}
    int token(){return serial;}
    boolean check(long now,long today,int hour,boolean unlocked){
        if(!unlocked || hour<6 || hour>=9){reset();return false;}
        if(today!=day || now<last || now-last>60000)reset();
        if(since<0){since=now;day=today;}
        last=now;
        return now-since>=REQUIRED;
    }
}
