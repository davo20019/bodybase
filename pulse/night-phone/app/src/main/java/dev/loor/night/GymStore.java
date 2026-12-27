package dev.loor.night;

import android.content.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Nearby equipment is private to this phone. Only the completed workout goes to the outbox. */
final class GymStore {
    static final ExecutorService disk=Executors.newSingleThreadExecutor();
    static File dir(Context c){return new File(c.getNoBackupFilesDir(),"workouts");}
    static File[] pending(Context c){return GymLog.pending(dir(c));}
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("gym",0);}
    static void recover(Context c){
        disk.execute(()->{
            saved(c); // purge expired local shortcuts even if the workout screen stays closed
            try{GymLog.recover(dir(c));}catch(IOException e){GymService.message="Workout recovery needs free storage. Reopen the app to retry.";}
            if(pending(c).length>0)PressureSync.retry(c);
        });
    }
    record Machine(String address,String name,String kind,int mode,long last){}
    static void forget(Context c,String address){prefs(c).edit().remove(address).apply();}
    static void remember(Context c,Machine d,long now){
        if(d.mode()==FitnessData.ONCE){forget(c,d.address());return;}
        try{
            var obj=new JSONObject().put("name",d.name()).put("kind",d.kind()).put("mode",d.mode()).put("last",now);
            prefs(c).edit().putString(d.address(),obj.toString()).apply();
        }catch(org.json.JSONException ignored){}
    }
    static List<Machine> saved(Context c){
        var out=new ArrayList<Machine>();
        for(var e:prefs(c).getAll().entrySet()){
            try{
                var o=new JSONObject((String)e.getValue());
                var d=new Machine(e.getKey(),o.getString("name"),o.getString("kind"),o.getInt("mode"),o.getLong("last"));
                if(FitnessData.remembered(d.mode(),d.last(),System.currentTimeMillis())){out.add(d);continue;}
            }catch(Exception ignored){}
            forget(c,e.getKey());
        }
        out.sort(Comparator.comparingLong(Machine::last).reversed());
        return out;
    }
}
