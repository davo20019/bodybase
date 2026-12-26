package dev.loor.night;
public final class MorningChecks {
    public static void main(String[] args){
        if(!MorningChecks.class.desiredAssertionStatus())throw new AssertionError();
        MorningUse use=new MorningUse();
        for(long t=0;t<600000;t+=30000)assert !use.check(t,1,5,true);
        for(long t=600000;t<930000;t+=30000)assert !use.check(t,1,6,true);
        int token=use.token();
        assert !use.check(930000,1,6,false);
        assert token!=use.token();
        for(long t=960000;t<1320000;t+=30000)assert !use.check(t,1,7,true);
        assert use.check(1320000,1,7,true);
        assert !use.check(1410000,1,7,true); // background execution gap
        assert !use.check(1415000,1,9,true);
        assert !use.check(1430000,2,6,true);
        System.out.println("Six-minute phone cue, interruption, day and time limits passed");
    }
}
