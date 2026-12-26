package dev.loor.pulse;
public class SpotChecks {
    public static void main(String[] args){
        if(!Spot.valid(2,97,12000,1000,12100))throw new AssertionError();
        for(Integer s:new Integer[]{null,-6,-5,-4,0,1,3})
            if(Spot.valid(s,97,12000,1000,12100))throw new AssertionError();
        for(Integer v:new Integer[]{null,-1,0,101})
            if(Spot.valid(2,v,12000,1000,12100))throw new AssertionError();
        if(Spot.valid(2,95,12000,13001,13500)||Spot.valid(2,95,32000,1000,32000))throw new AssertionError();
        System.out.println("Spot result checks passed");
    }
}
