package dev.loor.pulse;
public class BreathClockChecks {
    public static void main(String[] args){
        long[] boundaries={0,9999,10000,69999,70000,129999,130000,131000};
        int[] stage={0,0,1,1,2,2,3,3},seconds={10,1,60,1,60,1,0,0};
        for(int i=0;i<boundaries.length;i++){
            assert BreathClock.stage(boundaries[i])==stage[i];
            assert BreathClock.remaining(boundaries[i])==seconds[i];
        }
        System.out.println("Preparation and two 60-second intervals passed");
    }
}
