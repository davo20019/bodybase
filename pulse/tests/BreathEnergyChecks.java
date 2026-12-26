package dev.loor.night;
import java.util.Random;
public final class BreathEnergyChecks {
    public static void main(String[] args){
        short[] a=new short[1600];Random r=new Random(2);
        if(BreathEnergy.level(a)!=null)throw new AssertionError("silence");
        for(int i=0;i<a.length;i++)a[i]=(short)(600*Math.sin(i*.08));
        if(BreathEnergy.level(a)!=null)throw new AssertionError("tone");
        for(int i=0;i<a.length;i++)a[i]=(short)r.nextGaussian(0,150);
        int low=BreathEnergy.level(a);
        for(int i=0;i<a.length;i++)a[i]*=2;
        if(Math.abs(BreathEnergy.level(a)-low-60)>1)throw new AssertionError("gain");
        int clean=BreathEnergy.level(a);
        for(int i=0;i<a.length;i++)a[i]+=(short)(4200*Math.sin(i*2*Math.PI*673/16000));
        Integer mixed=BreathEnergy.level(a);
        if(mixed==null||Math.abs(mixed-clean)>30)throw new AssertionError("tone plus broadband noise");
        for(int i=0;i<a.length;i++)a[i]=(short)(6000*Math.sin(i*2*Math.PI*673/16000));
        if(BreathEnergy.level(a)!=null)throw new AssertionError("isolated off-bin tone");
        java.util.Arrays.fill(a,Short.MAX_VALUE);
        if(BreathEnergy.level(a)!=null)throw new AssertionError("clipping");
        System.out.println("Mic silence, tone, amplitude and clipping passed");
    }
}
