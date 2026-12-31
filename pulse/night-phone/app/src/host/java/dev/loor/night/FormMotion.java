package dev.loor.night;

/** Side-view estimates. Classify the observed movement independently of the plan.
 * A count needs a start pose, a sustained excursion and a return to the start. */
final class FormMotion {
    enum Move {
        SQUAT("Squat"), SPLIT("Split squat"), PRESS("Overhead press"), BRIDGE("Glute bridge");
        final String label;
        Move(String label){this.label=label;}
        boolean fits(String id){
            return switch(this){
                case SQUAT -> id.equals("chair_squat")||id.equals("goblet_squat");
                case SPLIT -> id.equals("split_squat");
                case PRESS -> id.equals("press");
                case BRIDGE -> id.equals("glute_bridge");
            };
        }
    }

    record Point(double x,double y){
        double distance(Point q){return Math.hypot(x-q.x,y-q.y);}
    }
    record Frame(Point shoulder,Point hip,Point knee,Point ankle,Point otherAnkle,Point wrist){}
    private static double angle(Point a,Point b,Point c){
        double norm=a.distance(b)*c.distance(b);
        if(norm<1)return Double.NaN;
        double dot=(a.x-b.x)*(c.x-b.x)+(a.y-b.y)*(c.y-b.y);
        return Math.toDegrees(Math.acos(Math.max(-1,Math.min(1,dot/norm))));
    }
    private Move candidate;
    Move detected;
    int reps;
    String cue="Stand sideways with your whole body in view.";
    private long last=-1,readySince=-1,excursion=-1,returned=-1;
    private double range,baseline;
    private boolean reached;

    void lost(){
        clearCycle();cue="Paused · Keep shoulder, hip, knee and ankle visible.";
    }
    private void clearCycle(){
        candidate=null;readySince=excursion=returned=-1;reached=false;range=0;
    }
    void frame(long ms,Frame f){
        if(ms<=last)return;
        if(last>=0 && ms-last>550)lost();
        last=ms;
        if(f==null){lost();return;}
        Point s=f.shoulder,h=f.hip,k=f.knee,a=f.ankle,w=f.wrist;
        double torso=s.distance(h),knee=angle(h,k,a),hip=angle(s,h,k);
        if(torso<25 || h.distance(k)<torso*.35 || k.distance(a)<torso*.35
                ||!Double.isFinite(knee+hip)){lost();return;}
        boolean floor=Math.abs(s.y-h.y)<.62*torso;
        boolean standing=h.y-s.y>.65*torso;
        if(candidate==null){
            if(floor && knee<130 && hip<147)candidate=Move.BRIDGE;
            else if(standing && knee>150){
                if(w!=null && Math.abs(w.y-s.y)<.42*torso)candidate=Move.PRESS;
                else candidate=squat(f,torso);
            }else {cue="Start upright or in the lowered bridge position.";return;}
            readySince=ms;
        }
        // Hands held at chest level are also common in squats.
        if(candidate==Move.PRESS && !reached && knee<145)candidate=squat(f,torso);
        if((candidate==Move.BRIDGE && !floor)||(candidate!=Move.BRIDGE && floor)
                ||(candidate==Move.PRESS && w==null)){lost();return;}
        double value=switch(candidate){
            case SQUAT,SPLIT -> 180-knee;
            case PRESS -> (s.y-w.y)/torso*90;
            case BRIDGE -> hip-120;
        };
        double threshold=switch(candidate){case PRESS -> 73;case BRIDGE -> 42;default -> 62;};
        double rest=switch(candidate){case PRESS -> 35;case BRIDGE -> 27;default -> 27;};
        if(value<=rest && !reached){
            if(ms-readySince>150)cue=reps==0?"Ready · Move at your usual pace.":cue;
            excursion=-1;range=0;
            return;
        }
        if(ms-readySince<150){clearCycle();return;}
        range=Math.max(range,value);
        if(!reached){
            if(value<threshold){excursion=-1;return;}
            if(excursion<0)excursion=ms;
            if(ms-excursion>=100)reached=true;
            return;
        }
        if(ms-excursion>9000){clearCycle();cue="Long pause · Reset to start.";return;}
        if(value>rest){returned=-1;return;}
        if(returned<0)returned=ms;
        if(ms-returned<120||ms-excursion<350)return;
        if(detected!=null && detected!=candidate){
            cue="Different movement detected. Reset to change exercises.";clearCycle();return;
        }
        detected=candidate;
        reps++;
        if(reps==1){baseline=range;cue="First rep measured. Keep the same camera angle.";}
        else if(range<baseline-12)
            cue=detected==Move.PRESS?"Wrist reached less height than earlier.":
                detected==Move.BRIDGE?"Less hip extension than earlier.":"Less knee bend than earlier.";
        else if(range>baseline+12)cue="More range than earlier reps.";
        else cue="Range looks consistent with earlier reps.";
        baseline=.8*baseline+.2*range;
        clearCycle();
    }
    private Move squat(Frame f,double torso){
        return f.otherAnkle!=null && f.ankle.distance(f.otherAnkle)>torso*.92?Move.SPLIT:Move.SQUAT;
    }
}
