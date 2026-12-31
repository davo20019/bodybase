package dev.loor.pulse;

import android.os.SystemClock;
import java.util.Locale;

/** Aggregate counters in the existing local battery report. Never store samples here. */
final class NightStats {
    private final long start=SystemClock.elapsedRealtime(), uptime=SystemClock.uptimeMillis();
    private long elapsed, awake, lastDelivery=-1, longest, events, bursts, sdkBatches, sdkPoints;
    private int flushes, deferrals, summaries, failedSummaries, parts, pendingFlushes;
    private long bytes, encodeCpu, connected, bluetoothMs, wifiMs, bluetoothCount, wifiCount;
    private boolean bluetooth, compact;
    private long summaryMs;
    private int summaryBt, summaryWifi;
    private String guard="Waiting for motion";
    private int nonWake, noBuffer;
    private boolean samsung;

    void sensor(boolean wake,boolean buffered){
        if(!wake)nonWake++;
        if(!buffered)noBuffer++;
    }
    void sdkGuard(){samsung=true;}
    void eligibility(boolean ok){guard=ok?"Eligible":"Protected";}
    void delivery(long now){
        events++;
        if(lastDelivery<0 || now-lastDelivery>20)bursts++;
        if(lastDelivery>=0)longest=Math.max(longest,now-lastDelivery);
        lastDelivery=now;
    }
    void sdkBatch(int count){sdkBatches++;sdkPoints+=count;}
    void sdkFlush(){flushes++;}
    void unconfirmed(int missing){pendingFlushes=missing;}
    void deferred(){deferrals++;}
    void summary(char route,long duration){
        summaryMs+=duration;
        if(route=='-')failedSummaries++;
        else{
            summaries++;
            if(route=='B')summaryBt++;
            if(route=='W')summaryWifi++;
        }
    }
    void stop(){
        if(elapsed==0){
            elapsed=SystemClock.elapsedRealtime()-start;
            awake=SystemClock.uptimeMillis()-uptime;
        }
    }
    synchronized void encoded(long size,long cpu){
        bytes+=size;encodeCpu+=cpu;parts++;
    }
    synchronized void link(boolean bt,boolean packed){
        disconnect();
        connected=SystemClock.elapsedRealtime();
        bluetooth=bt;
        compact|=packed;
        if(bt)bluetoothCount++;else wifiCount++;
    }
    synchronized void disconnect(){
        if(connected==0)return;
        long duration=SystemClock.elapsedRealtime()-connected;
        if(bluetooth)bluetoothMs+=duration;else wifiMs+=duration;
        connected=0;
    }
    synchronized String report(){
        long ms=elapsed>0?elapsed:SystemClock.elapsedRealtime()-start;
        long up=elapsed>0?awake:SystemClock.uptimeMillis()-uptime;
        long open=connected>0?SystemClock.elapsedRealtime()-connected:0;
        return String.format(Locale.US,
            "\nProcessor awake %.1f%% · %.0f s asleep\n%s · %d non-wake · %d without buffering%s"+
            "\n%d Android events · %d bursts · max gap %d ms\n%d SDK deliveries · %d points · %d watchdog flushes"+
            "\n%d files · %.2f MB · %.2f s encoding CPU\n%d bulk deferrals · %d summaries · %d failed"+
            "\nSummaries · %d Bluetooth · %d Wi-Fi · %.1f s"+
            "\nFile links · Bluetooth %d (%.1f s) · Wi-Fi %d (%.1f s)%s%s",
            100.0*Math.min(up,ms)/Math.max(1,ms),Math.max(0,ms-up)/1000.0,guard,nonWake,noBuffer,
            samsung?" · Samsung guard":"",events,bursts,longest,sdkBatches,sdkPoints,flushes,
            parts,bytes/1e6,encodeCpu/1e9,deferrals,summaries,failedSummaries,
            summaryBt,summaryWifi,summaryMs/1000.0,
            bluetoothCount,(bluetoothMs+(bluetooth?open:0))/1000.0,
            wifiCount,(wifiMs+(bluetooth?0:open))/1000.0,compact?" · compact":"",
            pendingFlushes>0?"\nMissing flush confirmations · "+pendingFlushes:"");
    }
}
