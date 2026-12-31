package dev.loor.pulse;

/** Wrist pose estimates only. Times are elapsed milliseconds, including device sleep. */
final class SleepPosition {
    enum Mode { OFF, LEARN, CUES }
    enum Action { NONE, PREVIEW, VIBRATE }
    enum Pose {
        LEFT("Left side"), BACK("Back"), RIGHT("Right side"), FRONT("Stomach"), UNKNOWN("Uncertain");
        final String label;
        Pose(String label){this.label=label;}
    }
    record Direction(double x,double y,double z){
        static Direction of(double x,double y,double z){
            double norm=Math.sqrt(x*x+y*y+z*z);
            return norm>0 && Double.isFinite(norm)?new Direction(x/norm,y/norm,z/norm):null;
        }
        double angle(Direction other){
            double dot=x*other.x+y*other.y+z*other.z;
            return Math.toDegrees(Math.acos(Math.max(-1,Math.min(1,dot))));
        }
    }

    // A 5-second sample window. Raw measurements never leave the existing recorder.
    static final class Window {
        long first=-1,last=-1;
        int n;
        double x,y,z,squares,px,py,pz;
        long firstMove=-1,lastMove=-1;
        int moves,impulses;
        boolean gap;
        void clear(){
            first=last=firstMove=lastMove=-1;
            n=moves=impulses=0;x=y=z=squares=0;gap=false;
        }
        void add(long ms,float a,float b,float c){
            if(ms<=last)return;
            if(last>=0&&ms-last>750){clear();gap=true;}
            if(!Float.isFinite(a)||!Float.isFinite(b)||!Float.isFinite(c)){clear();gap=true;return;}
            double norm=(double)a*a+(double)b*b+(double)c*c;
            if(first<0)first=ms;
            else{
                double change=(a-px)*(a-px)+(b-py)*(b-py)+(c-pz)*(c-pz);
                // Sample-to-sample direction changes plus departures from static gravity.
                if(change>.35*.35){
                    if(firstMove<0)firstMove=ms;
                    lastMove=ms;
                    moves++;
                    if(Math.abs(Math.sqrt(norm)-9.81)>.45)impulses++;
                }
            }
            px=a;py=b;pz=c;last=ms;n++;
            x+=a;y+=b;z+=c;squares+=norm;
        }
        boolean ready(){return first>=0&&last-first>=4900;}
        double scatter(){
            return n==0?Double.POSITIVE_INFINITY:
                Math.sqrt(Math.max(0,squares/n-(x*x+y*y+z*z)/(n*(double)n)));
        }
        Direction direction(){
            if(!ready()||n<30||scatter()>=.55)return null;
            double norm2=(x*x+y*y+z*z)/(n*(double)n);
            return norm2>=81&&norm2<=112?Direction.of(x,y,z):null;
        }
    }

    // A similarity score, not a probability. Runner-up must be a different body label.
    static final int STRONG=75;
    record Match(Pose pose,int score){
        boolean strong(){return pose!=Pose.UNKNOWN&&score>=STRONG;}
    }
    static final class Profile {
        static final int SLOTS=4;
        private final Direction[][] refs=new Direction[Pose.UNKNOWN.ordinal()][SLOTS];
        Direction get(Pose p,int slot){return refs[p.ordinal()][slot];}
        void set(Pose p,int slot,Direction d){refs[p.ordinal()][slot]=d;}
        int count(Pose p){
            int n=0;
            for(Direction d:refs[p.ordinal()])if(d!=null)n++;
            return n;
        }
        boolean ready(){return count(Pose.LEFT)>0&&count(Pose.BACK)>0&&count(Pose.RIGHT)>0;}
        Pose conflict(Pose pose,int slot,Direction d){
            for(Pose p:Pose.values()){
                if(p==Pose.UNKNOWN)continue;
                for(int i=0;i<SLOTS;i++){
                    Direction ref=get(p,i);
                    if(ref==null||(p==pose&&i==slot))continue;
                    if(d.angle(ref)<(p==pose?10:40))return p;
                }
            }
            return null;
        }
        Match score(Direction d,double scatter){
            if(!ready()||d==null||!Double.isFinite(scatter)||scatter>=.55)return new Match(Pose.UNKNOWN,0);
            double best=181,second=181;
            Pose winner=Pose.UNKNOWN;
            for(Pose p:Pose.values()){
                if(p==Pose.UNKNOWN)continue;
                double angle=181;
                for(Direction ref:refs[p.ordinal()])if(ref!=null)angle=Math.min(angle,ref.angle(d));
                if(angle<best){second=best;best=angle;winner=p;}
                else second=Math.min(second,angle);
            }
            double margin=second-best;
            int score=(int)Math.round(55*Math.max(0,1-best/45)+30*Math.min(1,margin/35)
                +15*Math.max(0,1-scatter/.55));
            if(best>28||margin<12)return new Match(Pose.UNKNOWN,Math.min(score,STRONG-1));
            return new Match(winner,score);
        }
    }

    static final long MINUTE=60_000, SETTLE=10*MINUTE, HOLD=3*MINUTE, COOLDOWN=15*MINUTE;
    static final int MAX_PER_NIGHT=4;
    final long[] time=new long[Pose.values().length];
    private long readyAt,since=-1,last=-1,next,anchorEnd=-1;
    private Pose anchor=Pose.UNKNOWN;
    private Direction origin;
    private long firstMove=-1,lastMove=-1;
    private int moves,impulses;
    private boolean candidate,confirmed;
    Pose pose=Pose.UNKNOWN;
    int attempts,turns,rejected,score;
    long weakMs;
    boolean paused;
    SleepPosition(long start){readyAt=start+SETTLE;}
    private void forgetMotion(){
        firstMove=lastMove=-1;
        moves=impulses=0;
    }
    void reset(long ms){
        pose=anchor=Pose.UNKNOWN;
        since=last=anchorEnd=-1;
        origin=null;
        candidate=confirmed=false;
        score=0;
        forgetMotion();
        readyAt=Math.max(readyAt,ms+HOLD);
    }
    boolean observe(Profile profile,Window w,boolean eligible){
        long ms=w.last;
        if(!w.ready()||ms<=last)return false;
        if(!eligible){reset(ms);return false;}
        if(w.gap||(last>=0&&w.first-last>750))reset(ms);
        last=ms;
        if(w.moves>0){
            if(firstMove<0)firstMove=w.firstMove;
            lastMove=w.lastMove;
            moves+=w.moves;impulses+=w.impulses;
        }
        Direction direction=w.direction();
        Match match=profile.score(direction,w.scatter());
        score=match.score();
        Pose current=match.strong()?match.pose():Pose.UNKNOWN;
        long duration=Math.min(ms-w.first+100,5200);
        time[current.ordinal()]+=duration;
        if(current==Pose.UNKNOWN){
            if(direction!=null)weakMs+=duration;
            pose=Pose.UNKNOWN;
            since=-1;
            candidate=confirmed=false;
            return false;
        }
        if(current!=pose){
            // Do not promote a sudden arm flip, drift, or an old movement after a gap.
            boolean changed=origin!=null&&current!=anchor&&ms-anchorEnd<=20_000;
            candidate=changed && origin.angle(direction)>=45 && moves>=6 && impulses>=2
                && lastMove-firstMove>=900 && lastMove-firstMove<=12_000;
            if(changed&&!candidate)rejected++;
            pose=current;since=w.first;
            confirmed=false;
            anchor=Pose.UNKNOWN;origin=null;
        }
        if(ms-since+100>=30_000){
            if(candidate&&!confirmed){confirmed=true;turns++;}
            origin=direction;anchor=current;anchorEnd=ms;
            forgetMotion();
        }
        return confirmed&&current!=Pose.LEFT&&!paused&&ms>=readyAt
            &&ms-since+100>=HOLD&&attempts<MAX_PER_NIGHT;
    }
    Action action(boolean due,Mode mode,boolean pulseFresh,boolean charging,long ms){
        if(!due||mode==Mode.OFF||!pulseFresh||charging||paused||ms<next||attempts>=MAX_PER_NIGHT)
            return Action.NONE;
        attempts++;
        next=ms+COOLDOWN;
        return mode==Mode.LEARN?Action.PREVIEW:Action.VIBRATE;
    }
}
