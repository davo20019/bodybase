package dev.loor.night;
import java.io.*;

public final class CheckClockChecks {
    private static final String ACTION="check/"+"a".repeat(32);
    private static final long MAC=1800000000000L;
    private static final String RESPONSE="workoutpulse://night-v1/"+ACTION+"/"+MAC+"/"+"b".repeat(64);
    private interface Probe {void run()throws IOException;}
    private static void rejected(Probe p)throws IOException{
        try{p.run();throw new AssertionError("Unexpectedly accepted");}
        catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        for(long uptime:new long[]{5000,5000000,3000000000L}){
            for(long rtt:new long[]{0,1,19,100,499,500}){
                long end=uptime+rtt;
                CheckClock c=new CheckClock(ACTION,RESPONSE,uptime,end);
                if(c.epochAt(end+25)!=MAC+25+(rtt+1)/2||!RESPONSE.equals(c.target))
                    throw new AssertionError("Unexpected anchor");
                rejected(()->c.epochAt(end-1));
                rejected(()->c.epochAt(end+3001));
            }
        }
        rejected(()->new CheckClock(ACTION,RESPONSE,100,601));
        rejected(()->new CheckClock(ACTION,RESPONSE,100,99));
        rejected(()->new CheckClock(ACTION,RESPONSE.replace("/check/","/start/"),100,120));
        rejected(()->new CheckClock("check/"+"c".repeat(32),RESPONSE,100,120));
        rejected(()->new CheckClock(ACTION,RESPONSE+"0",100,120));
        rejected(()->new CheckClock(ACTION,null,100,120));
        System.out.println("Elapsed-time anchors, latency, freshness and ticket format passed");
        if(args.length!=0){
            BufferedReader in=new BufferedReader(new InputStreamReader(System.in));
            String line;
            int count=0;
            while((line=in.readLine())!=null){
                String[] fields=line.split(" ");
                long send=Long.parseLong(fields[1]),recv=Long.parseLong(fields[2]),now=Long.parseLong(fields[3]);
                CheckClock clock=new CheckClock(fields[0],fields[4],send,recv);
                if(Math.abs(clock.epochAt(recv)-now)>(recv-send+1)/2+3)
                    throw new AssertionError("Outside timing bounds");
                count++;
            }
            if(count==0)throw new AssertionError();
            System.out.println(count+" live receiver timestamps passed");
        }
    }
}
