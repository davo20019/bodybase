package dev.loor.pulse;
public final class WorkoutChecks {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        long t=1800000000000L;
        String token="a".repeat(64);
        for(String uri:args){
            check(NightCommand.verifyWorkout(uri,token,t,0)!=null);
            check(NightCommand.verify(uri,token,t,0)==null);
            check(NightCommand.verifyWorkout(uri.replace("workout-v1","night-v1"),token,t,0)==null);
            check(NightCommand.verifyWorkout(uri,token,t,t)==null);
            check(NightCommand.verifyWorkout(uri,token,t+45001,0)==null);
            check(NightCommand.verifyWorkout(uri,"b".repeat(64),t,0)==null);
        }
        check(NightCommand.verifyWorkout(args[0].replace("/start/","/stop/"),token,t,0)==null);
        check(WorkoutPolicy.ready(16,false,1));
        check(!WorkoutPolicy.ready(15,false,1));
        check(!WorkoutPolicy.ready(-1,false,1));
        check(!WorkoutPolicy.ready(70,true,1));
        check(!WorkoutPolicy.ready(70,false,0));
        check(!WorkoutPolicy.ready(70,false,Float.NaN));
        check(!WorkoutPolicy.expired(300000,1000,0));
        check(WorkoutPolicy.expired(301000,1000,0));
        check(!WorkoutPolicy.expired(301000,1000,3000));
        check(WorkoutPolicy.expired(303000,1000,3000));
        check(WorkoutPolicy.measured(t,13000,12500)==t-500);
        check(WorkoutPolicy.measured(t,13000,8000)==0);
        System.out.println("Workout tickets, contact, power, offline stop and measured times passed");
    }
}
