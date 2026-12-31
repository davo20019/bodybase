package dev.loor.night;

public final class WorkoutDisplayChecks {
    public static void main(String[] args){
        var view=new WorkoutDisplay();
        var bike=new FitnessData.Sample();
        bike.power=130;bike.cadence=150;bike.pulse=90;
        assert !view.live() && !view.recent(1000);
        view.begin("bike",1000);
        view.sample(bike,"key",1000);
        assert view.watch("old",2000).isEmpty();
        assert view.watch("key",2000).equals("bike|1|Recording|130 W / 75 rpm");
        assert view.readings(2000).contains("90 bpm");
        assert view.point(58,2000)==130;
        assert Float.isNaN(view.point(59,2000));
        assert view.status(6001).equals("Reconnecting") && view.readings(6001).isEmpty();
        assert view.watch("key",6200).endsWith("Reconnecting|");
        bike.cadence=0;bike.pulse=null;
        view.sample(bike,"key",7000);
        assert view.status(7000).equals("Paused") && view.readings(7000).isEmpty();
        view.disconnect();
        assert view.status(7100).equals("Reconnecting");
        bike.cadence=158;
        view.sample(bike,"key",8000);
        assert view.watch("key",8100).contains("79 rpm");
        view.pulse(82,70100);view.recover();
        assert view.watch("key",70100).endsWith("Recovery|");
        view.end(70500);
        assert !view.live() && !view.recent(70500) && view.watch("key",70500).isEmpty();
        view.saved(70700);
        assert view.recent(71000) && !view.recent(130700) && view.time(71000).contains("82 bpm");
        var belt=new FitnessData.Sample();
        belt.speed=680;belt.incline=25;
        view.begin("treadmill",90000);view.sample(belt,"two",90000);
        assert view.watch("two",90000).endsWith("6.8 km/h / 2.5%");
        assert !view.recent(90000) && Float.isNaN(view.point(58,90000));
        assert WorkoutDisplay.clock(3661000).equals("1:01:01");
        var row=new FitnessData.Sample();row.rate=56;
        assert row.compact("rower").equals("28 spm");
        row.speed=420;
        assert row.compact("elliptical").equals("28 spm / 4.2 km/h");
    }
}
