package dev.loor.pulse;

import java.util.Map;

/** One foreground set. Keep aggregate features only, never a sensor trace. */
final class StrengthMotion {
    int reps;
    private long previous=-1, peak=-1, lastRep=-1, firstRep=-1, lastMotion=-1;
    private double filtered, gravity, energy, rotation, gx, gy, gz;
    private int samples, spins, sign;
    private boolean armed;

    void rotate(double x,double y,double z){
        double rate=Math.sqrt(x*x+y*y+z*z);
        if(Double.isFinite(rate)){rotation+=Math.min(8,rate);spins++;}
    }

    // After a short stationary calibration, require both halves of a vertical
    // acceleration cycle. A long pause or a gap cannot complete a partial rep.
    void sample(long ms,double x,double y,double z){
        double g=Math.sqrt(x*x+y*y+z*z);
        if(!Double.isFinite(g)||g<1||g>35||ms<=previous)return;
        long dt=ms-previous;
        previous=ms;
        if(samples<20){
            gravity+=(g-gravity)/(++samples);
            gravity=Math.max(9.4,Math.min(10.2,gravity));
            return;
        }
        if(dt>250){
            filtered=0; peak=-1; sign=0; armed=false;
        }
        filtered+=(g-gravity-filtered)*(1-Math.exp(-dt/95.0));
        samples++; gx+=x/g; gy+=y/g; gz+=z/g; energy+=filtered*filtered;
        if(Math.abs(filtered)<0.17){armed=true;return;}
        if(Math.abs(filtered)<0.48)return;
        lastMotion=ms;
        int direction=filtered>0?1:-1;
        if(!armed)return;
        armed=false;
        if(peak<0||ms-peak>3500){
            sign=direction; peak=ms; return;
        }
        if(direction==sign||ms-peak<220)return;
        if(lastRep<0||ms-lastRep>=750){
            if(reps==0)firstRep=ms;
            lastRep=ms; reps++;
        }
        peak=-1;
    }

    boolean ready(){return samples>=20;}
    boolean resting(long ms){return reps>0 && ms-lastMotion>=4500;}
    double seconds(){return reps<2?0:(lastRep-firstRep)/1000.0/(reps-1);}

    // A local nearest-neighbor match against explicitly confirmed examples.
    // Orientation, acceleration, angular speed and cadence are wrist-specific.
    double[] features(){
        int n=samples-20;
        if(reps<3||n<50)return null;
        return new double[]{gx/n,gy/n,gz/n,Math.sqrt(energy/n)*.35,
            spins==0?0:rotation/spins*.5,seconds()*.15};
    }
    static String recognize(double[] sample,Map<String,double[]> examples){
        if(sample==null||examples.size()<2)return null;
        double best=Double.POSITIVE_INFINITY,second=best;
        String name=null;
        for(var item:examples.entrySet()){
            double d=0;
            for(int i=0;i<sample.length;i++){
                double delta=sample[i]-item.getValue()[i];
                d+=delta*delta;
            }
            if(d<best){second=best;best=d;name=item.getKey();}
            else second=Math.min(second,d);
        }
        return best<.15 && second-best>.08?name:null;
    }
}
