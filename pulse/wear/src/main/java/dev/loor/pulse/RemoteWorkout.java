package dev.loor.pulse;

import android.app.Activity;
import android.content.Intent;

/** Separate URI, replay counter and service ownership from Night. */
public final class RemoteWorkout extends Activity {
    @Override protected void onResume(){
        super.onResume();
        try {
            var prefs=getSharedPreferences("mac",0);
            String[] cmd=NightCommand.verifyWorkout(getIntent().getDataString(),prefs.getString("token",null),
                System.currentTimeMillis(),prefs.getLong("lastWorkoutCommand",0));
            if(cmd==null || !prefs.edit().putLong("lastWorkoutCommand",Long.parseLong(cmd[3])).commit())return;
            PulseService active=PulseService.active;
            if(cmd[1].equals("stop")){
                if(active!=null && !active.night && cmd[2].equals(active.workoutId))active.workoutEnded();
                return;
            }
            if(active!=null || DirectActivity.busy || !NightSchedule.allowed(this,NightSchedule.HEART)
                    || cmd[2].equals(prefs.getString("lastWorkoutId","")))return;
            if(!prefs.edit().putString("lastWorkoutId",cmd[2]).commit())return;
            startForegroundService(new Intent(this,PulseService.class).setAction("WORKOUT_WIFI")
                .putExtra("workoutId",cmd[2]).putExtra("wifi",true));
        }catch(RuntimeException ignored){
            // The Mac requests one Pixel notice if no live pulse arrives.
        }finally{finish();}
    }
}
