package dev.loor.pulse;

import dev.loor.brand.PulseWindow;
import java.util.ArrayList;
import static dev.loor.brand.PulseWindow.*;

public final class DayTransferChecks {
    public static void main(String[] args){
        if(!DayTransferChecks.class.desiredAssertionStatus())throw new AssertionError();
        var schedule=new DayTransfer();
        assert schedule.due(15*MINUTE,true,false);
        assert !schedule.due(29*MINUTE,false,false);
        assert schedule.due(30*MINUTE,false,false);
        schedule.result(false);
        assert !schedule.due(15*MINUTE,true,false);
        schedule.result(false);
        assert !schedule.due(59*MINUTE,true,false);
        assert schedule.due(60*MINUTE,false,false);
        assert schedule.due(15*MINUTE,false,true);
        assert !schedule.reconnect(MINUTE-1) && schedule.reconnect(MINUTE);
        schedule.result(true);
        assert schedule.due(15*MINUTE,true,false);
        long now=1_900_000_000_000L;
        var all=new ArrayList<PulseWindow.Point>();
        for(long at=start(now);at<=now;at+=MINUTE)all.add(new Point(at,70));
        var first=new ArrayList<>(all);
        first.remove(30);
        first.remove(first.size()-1);
        schedule.select("one",first,now,false);
        assert first.size()==1438;
        schedule.confirm(first);
        for(int i=0;i<2;i++){
            var delta=new ArrayList<>(all);
            schedule.select("one",delta,now,false);
            assert delta.size()==2 && delta.get(0).equals(all.get(30));
            assert decode(encode(delta),now).equals(delta);
            if(i==1)schedule.confirm(delta); // retry after missing receipt
        }
        var empty=new ArrayList<>(all);
        schedule.select("one",empty,now,false);
        assert empty.isEmpty();
        schedule.select("one",all,now,true);
        assert all.size()==1440;
        schedule.select("two",all,now,false);
        assert all.size()==1440;
        System.out.println("Daytime delta, missed receipts, late data, manual refresh, receiver changes and backoff passed");
    }
}
