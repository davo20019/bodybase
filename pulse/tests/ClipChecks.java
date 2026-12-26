package dev.loor.night;
import java.util.*;
public class ClipChecks {
    public static void main(String[] args){
        List<Long> times=new ArrayList<>();
        ClipBuffer.Sink check=(t,b)->{
            for(int i=0;i<b.length;i+=31200){
                long time=t+975L*(i/31200);
                int raw=(short)((b[i]&255)|(b[i+1]<<8));
                if(raw!=-time/975)throw new AssertionError("PCM/clock mismatch");
                times.add(time/975);
            }
        };
        short[] window=new short[15600];
        ClipBuffer c=new ClipBuffer(false,check);
        for(int i=0;i<45;i++){
            window[0]=(short)-i;
            c.accept(i*975L,i==37?null:window,i==8||i==12||i==21||i==36||i==40);
        }
        c.finish();
        List<Long> expected=new ArrayList<>();
        for(long i=3;i<=44;i++)if(i<=26||i>=31&&i!=37)expected.add(i);
        if(!times.equals(expected))throw new AssertionError(times);
        times.clear(); c=new ClipBuffer(true,check);
        for(int i=0;i<36;i++){window[0]=(short)-i;c.accept(i*975L,window,false);}
        c.finish();if(times.size()!=36)throw new AssertionError();
        System.out.println("Clip selection, PCM bytes and timestamps passed");
    }
}
