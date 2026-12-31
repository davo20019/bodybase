package dev.loor.night;

import static dev.loor.night.WatchSleep.Action.*;

public class WatchSleepChecks {
    public static void main(String[] args){
        WatchSleep s=new WatchSleep();
        assert s.event("renew","A",0)==IGNORE;
        assert s.event("start","A",1)==START;
        assert s.event("start","A",3)==CONTINUE;
        assert s.event("start","B",5)==IGNORE;
        assert s.event("stop","B",9)==IGNORE;
        assert s.event("renew","A",300000)==CONTINUE;
        assert !s.expired(400000);
        assert s.event("stop","A",410000)==STOP;
        assert s.event("start","A",410010)==IGNORE;
        assert s.event("start","B",500000)==START;
        assert s.expired(500000+WatchSleep.TIMEOUT);
        assert s.event("renew","B",500000+WatchSleep.TIMEOUT)==STOP;
        assert s.event("stop","C",900000)==IGNORE;
        assert s.event("start","C",900010)==IGNORE;
    }
}
