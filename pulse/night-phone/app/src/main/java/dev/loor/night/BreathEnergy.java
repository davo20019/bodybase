package dev.loor.night;

import java.util.Arrays;

/** One 100 ms block at 16 kHz -> one broadband level. No spectral data leaves this method. */
final class BreathEnergy {
    private static final int N=400, FIRST=8, BINS=73;
    private static final double[] WINDOW=new double[N], COEFF=new double[BINS];
    private static final double WINDOW_ENERGY;
    static {
        double energy=0;
        for(int i=0;i<N;i++){
            double a=2*Math.PI*i/N;
            WINDOW[i]=.35875-.48829*Math.cos(a)+.14128*Math.cos(2*a)-.01168*Math.cos(3*a);
            energy+=WINDOW[i]*WINDOW[i];
        }
        WINDOW_ENERGY=energy;
        for(int k=0;k<BINS;k++)COEFF[k]=2*Math.cos(2*Math.PI*(FIRST+k)/N);
    }

    static Integer level(short[] pcm){
        if(pcm.length!=4*N)return null;
        int clipped=0;
        for(short value:pcm)if(Math.abs((int)value)>=32000)clipped++;
        if(clipped>4)return null;
        // Four short Blackman-Harris windows. Goertzel power from 320 to 3200 Hz.
        // Suppress narrow tones without dropping the entire 100 ms block.
        double[] power=new double[BINS], windowed=new double[N];
        for(int start=0;start<pcm.length;start+=N){
            for(int i=0;i<N;i++)windowed[i]=pcm[start+i]*WINDOW[i];
            for(int k=0;k<BINS;k++){
                double a=0,b=0,c=COEFF[k];
                for(double x:windowed){
                    double next=x+c*a-b;
                    b=a;a=next;
                }
                power[k]+=Math.max(0,a*a+b*b-c*a*b);
            }
        }
        Arrays.sort(power);
        double cap=6*power[BINS/2],sum=0;
        for(double value:power)sum+=Math.min(value,cap);
        double meanSquare=sum/(BINS*4*WINDOW_ENERGY);
        if(meanSquare<1)return null;
        return (int)Math.max(-1200,Math.min(0,Math.round(100*Math.log10(meanSquare/1073741824.))));
    }
}
