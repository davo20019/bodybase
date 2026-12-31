package dev.loor.night;

import com.google.gson.GsonBuilder;

/** Synthetic Bluetooth sessions. No device or Android clock needed. */
public final class LiveOximeterChecks {
    public static void main(String[] args){
        var session=LiveOximeter.begin();
        assert !session.snapshot(30,0).connected();
        boolean[] connected={true};
        session.connecting(()->connected[0]);
        session.connected();
        var empty=session.snapshot(30,0);
        assert empty.connected()&&!empty.fresh()&&empty.age_ms()==null;
        var reading=new PulseOximeter.Reading(96,72,-1);
        var worn=new RingSync.Sample(reading,RingSync.State.WORN);
        for(int i=0;i<140;i++){
            var saved=session.sample(worn,true,100000+i*500,i*500);
            assert saved.timestamp_ms()==100000+i*500 && saved.spo2_pct()==96 && saved.pulse_bpm()==72;
        }
        assert session.snapshot(120,70000).recent().size()==120;
        var s=session.snapshot(2,70000);
        assert s.fresh()&&s.contact().equals("worn")&&s.spo2_pct()==96&&s.pulse_bpm()==72;
        assert s.timestamp_ms()==169500&&s.age_ms()==500;
        assert s.recent().size()==2&&s.recent().get(0).timestamp_ms()==169000;
        assert session.snapshot(0,81499).fresh()&&session.snapshot(0,81499).recent().isEmpty();
        var stale=session.snapshot(30,81500);
        assert stale.connected()&&!stale.fresh()&&stale.age_ms()==12000&&stale.contact().equals("unknown");
        assert stale.spo2_pct()==null&&stale.pulse_bpm()==null&&stale.recent().isEmpty();
        session.sample(worn,true,5000,82000); // A wall-clock adjustment never revives stale values.
        assert session.snapshot(2,82000).recent().size()==1;
        for(var state:new RingSync.State[]{RingSync.State.OFF,RingSync.State.FINISHED,RingSync.State.UNKNOWN}){
            session.sample(worn,true,5100,82100);
            assert session.sample(new RingSync.Sample(reading,state),true,5200,82200)==null;
            var lost=session.snapshot(2,82200);
            assert lost.contact().equals(state==RingSync.State.UNKNOWN?"unknown":"off");
            assert !lost.fresh()&&lost.spo2_pct()==null&&lost.pulse_bpm()==null&&lost.recent().isEmpty();
        }
        session.sample(new RingSync.Sample(new PulseOximeter.Reading(0,65,80),RingSync.State.WORN),true,6000,83000);
        var partial=session.snapshot(1,83000);
        assert partial.fresh()&&partial.pulse_bpm()==65&&partial.spo2_pct()==null;
        String json=new GsonBuilder().serializeNulls().create().toJson(partial);
        assert json.contains("\"spo2_pct\":null")&&!json.contains("battery")&&!json.contains("elapsed");
        session.sample(new RingSync.Sample(new PulseOximeter.Reading(0,0,80),RingSync.State.WORN),true,6100,83100);
        assert !session.snapshot(1,83100).fresh()&&session.snapshot(1,83100).recent().isEmpty();
        session.sample(worn,true,6200,83200);
        session.transfer();
        assert session.snapshot(1,83200).recent().isEmpty()&&!session.snapshot(1,83200).fresh();
        var manual=LiveOximeter.begin();
        manual.connecting(()->connected[0]);
        manual.connected();
        assert manual.sample(new RingSync.Sample(reading,RingSync.State.UNKNOWN),false,7000,84000)==null;
        session.disconnect();
        assert LiveOximeter.current()==manual&&manual.snapshot(1,84000).fresh();
        assert manual.snapshot(1,84000).contact().equals("unknown");
        connected[0]=false;
        assert !manual.snapshot(1,84000).connected();
        assert manual.sample(worn,true,7200,84200)==null;
        assert !manual.snapshot(1,84200).fresh()&&manual.snapshot(1,84200).recent().isEmpty();
        System.out.println("Live oximeter checks passed");
    }
}
