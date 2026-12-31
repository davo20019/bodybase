package dev.loor.night;

/** A workout pulse and its receipt time on the phone's elapsed clock. */
record WorkoutPulse(String source, int bpm, long at) {
    private boolean fresh(long now){
        return at<=now && now-at<=5000;
    }
    static WorkoutPulse select(long now,WorkoutPulse sensor,WorkoutPulse watch){
        if(sensor!=null&&sensor.fresh(now))return sensor;
        return watch!=null&&watch.fresh(now)?watch:null;
    }
    static String sensorType(String advertisedName){
        return PolarH10.matches(advertisedName)?"polar_h10":"bluetooth";
    }
}
