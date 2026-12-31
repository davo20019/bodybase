package dev.loor.pulse;

import dev.loor.brand.PulseWindow.Point;
import java.util.ArrayList;
import java.util.List;

/** Standalone JVM regressions for watch presentation and receiver consent. */
public final class WatchUxChecks {
    public static void main(String[] args){
        var live=new WorkoutScreen("Bike",60,"Recording","90 W / 65 rpm",1000);
        assert live.seconds(3500,true)==62;
        assert live.seconds(3500,false)==60;
        assert live.seconds(6001,true)==60;
        assert live.metric(3500,true,0).equals("90 W");
        assert live.metric(3500,true,-1).equals("65 rpm");
        assert live.metric(3500,true,2).equals("90 W");
        for(String state:List.of("Paused","Recovery","Reconnecting")){
            var frame=new WorkoutScreen("Bike",60,state,"90 W",1000);
            assert frame.seconds(4500,true)==60;
            assert frame.metric(4500,true,0).equals(state);
        }

        var peers=new Approval<String>();
        assert peers.subscribe("A");
        long first=peers.request();
        peers.approve(first);
        peers.disconnect("A");
        assert peers.subscribe("B")&&peers.changed();
        assert peers.decline(first)==null&&peers.waiting();
        long second=peers.request();
        assert peers.decline(second).equals("B");
        assert peers.subscribe("C");
        peers.approve(second);
        assert peers.waiting()&&!peers.sharing();
        peers.disconnect("C");
        assert peers.subscribe("A")&&peers.sharing();

        var transfer=new DayTransfer();
        for(boolean full:List.of(false,true)){
            var points=new ArrayList<>(List.of(new Point(60000,70),new Point(120000,71),new Point(180000,72)));
            transfer.select("new",points,180000,full,120000);
            assert points.equals(List.of(new Point(180000,72)));
        }
    }
}
