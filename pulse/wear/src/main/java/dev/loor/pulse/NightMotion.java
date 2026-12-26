package dev.loor.pulse;

/** Timing heuristics only. No sleep-stage inference. No samples persisted by the bedtime check. */
final class NightMotion {
    private double x,y,z;
    private long previous=-1,minute=-1,second=-1;
    private int changes,observations,activeSeconds,coveredSeconds,history,minutes;
    private boolean moving;
    boolean morningDone;
    private long lastMove=-1,priorMove=-1,hint=-1;

    // Only the paired phone's signed, sustained-unlock cue may call this.
    void phoneAwake(long elapsed){hint=elapsed;}
    boolean awake(long elapsed){
        if(morningDone)return true;
        long s=elapsed/1000;
        return worn!=0 && hint>=0 && elapsed>=hint && elapsed-hint<=120000
            && priorMove>=0 && s>=lastMove && s-priorMove<=600
            && previous>=0 && elapsed-previous<=10000;
    }
    int worn=-1;
    float lux=-1;

    void motion(long ms,float a,float b,float c,boolean morning){
        if(previous>=0 && ms<=previous)return;
        boolean changed=previous>=0 && ms-previous<=500 &&
            (a-x)*(a-x)+(b-y)*(b-y)+(c-z)*(c-z)>.64;
        x=a;y=b;z=c;previous=ms;
        if(!morning){observations++;if(changed)changes++;return;}
        long m=ms/60000,s=ms/1000;
        if(minute!=m){
            if(m!=minute+1){history=minutes=0;}
            else{
                history=((history<<1)|(coveredSeconds>=50&&activeSeconds>=15?1:0))&1023;
                minutes++;
                if(minutes>=10&&Integer.bitCount(history)>=8&&(history&3)==3)morningDone=true;
            }
            minute=m;activeSeconds=coveredSeconds=0;
        }
        if(second!=s){second=s;coveredSeconds++;moving=false;}
        if(changed&&!moving){
            moving=true;activeSeconds++;
            priorMove=lastMove;lastMove=s;
        }
    }
    boolean quiet(){return worn==1&&lux>=0&&lux<=10&&observations>=35&&changes<=2;}
    boolean start(long now,long fallback,long lastQuiet){
        if(worn==0)return false;
        if(now>=fallback)return true;
        return quiet()&&now-lastQuiet>=600000&&now-lastQuiet<=1200000;
    }
}
