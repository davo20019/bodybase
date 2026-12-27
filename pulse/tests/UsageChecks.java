package dev.loor.night;

import java.util.*;
import static dev.loor.night.UsageMath.*;

public final class UsageChecks {
    private static Event e(int type,String app,long at){return new Event(type,app,"Main",at*1000);}
    private static void same(List<Use> got,Use... want){
        if(!got.equals(List.of(want)))throw new AssertionError(got+" wanted "+List.of(want));
    }
    private static Use use(String app,long a,long b){return new Use(app,a*1000,b*1000);}
    public static void main(String[] args){
        var home=Set.of("home");
        same(uses(List.of(e(RESUMED,"a",10),e(PAUSED,"a",40),e(RESUMED,"home",40),e(PAUSED,"home",50),e(RESUMED,"b",50),e(SCREEN_OFF,"android",90)),home,-1),
            use("a",10,40),use("b",50,90));
        // Two screens of the same app are one use, whichever order Android reports them in.
        same(uses(List.of(e(RESUMED,"a",10),e(PAUSED,"a",20),new Event(RESUMED,"a","Second",20500),e(STOPPED,"a",21),new Event(PAUSED,"a","Second",30000)),home,-1),use("a",10,30));
        // Side by side: only the newest counts, then the other one again.
        same(uses(List.of(e(RESUMED,"a",10),e(RESUMED,"b",20),e(PAUSED,"b",30),e(PAUSED,"a",40)),home,-1),use("a",10,20),use("b",20,30),use("a",30,40));
        // Still open now, or lit off.
        same(uses(List.of(e(RESUMED,"a",10)),home,25000),use("a",10,25));
        same(uses(List.of(e(RESUMED,"a",10)),home,-1));
        // An empty battery: hours without power are not use.
        same(uses(List.of(e(RESUMED,"a",10),e(UNLOCKED,"android",12),e(STARTUP,"android",9000),e(RESUMED,"b",9010),e(SHUTDOWN,"android",9020)),home,-1),use("a",10,12),use("b",9010,9020));
        // An app that never said it closed does not come back after the home screen.
        same(uses(List.of(e(RESUMED,"a",10),e(RESUMED,"home",20),e(RESUMED,"b",30),e(PAUSED,"b",40)),home,99000),use("a",10,20),use("b",30,40));
        same(clip(List.of(use("a",10,40),use("b",50,90)),20000,50500),use("a",20,40));
        var totals=totals(List.of(use("a",0,5),use("b",5,30),use("a",30,40)));
        if(!new ArrayList<>(totals.keySet()).equals(List.of("b","a"))||totals.get("a")!=15000)throw new AssertionError(totals);
        if(unlocks(List.of(e(UNLOCKED,"x",5),e(UNLOCKED,"x",10),e(RESUMED,"x",6)),5000,10000)!=1)throw new AssertionError();
        System.out.println("Phone use checks passed");
    }
}
