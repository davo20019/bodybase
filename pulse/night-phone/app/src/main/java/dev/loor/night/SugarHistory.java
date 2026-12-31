package dev.loor.night;

import android.content.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Blood sugar history as the paired Mac worked it out. The last copy stays here, so it opens away from home too. */
final class SugarHistory {
    record Before(String what,String name,long at,long from,int minutes){}
    record Reading(long at,int value,String when,String says,List<Before> before,String id,int revision){}
    /** Oldest first. A usual range is there only once the Mac has enough readings of that kind. */
    record All(List<Reading> readings,Map<String,int[]> usual,Map<String,String> trend){}

    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("sugar_history",0);}
    static All saved(Context c){
        try{return read(prefs(c).getString("json","{}"));}catch(JSONException e){return new All(List.of(),Map.of(),Map.of());}
    }
    /** Says on the main thread whether the Mac answered. */
    static void refresh(Context context,java.util.function.Consumer<Boolean> done){
        Context c=context.getApplicationContext();
        worker.execute(()->{
            boolean[] ok={false};
            try{
                if(PhoneHost.LOCAL){
                    String line=PhoneHost.call(c,"history");
                    read(line);
                    prefs(c).edit().putString("json",line).apply();
                    ok[0]=true;
                }else Push.connected(c,(socket,out)->{
                    out.write("{\"history\":\"glucose\"}\n".getBytes(StandardCharsets.US_ASCII));out.flush();
                    String line=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8)).readLine();
                    if(line==null)return;
                    read(line);
                    prefs(c).edit().putString("json",line).apply();ok[0]=true;
                });
            }catch(Exception ignored){
                // Never print a reading or include it in an error message.
            }
            c.getMainExecutor().execute(()->done.accept(ok[0]));
        });
    }
    private static String text(JSONObject o,String key){return o.isNull(key)?null:o.optString(key);}
    private static All read(String json)throws JSONException {
        var all=new JSONObject(json);
        var readings=new ArrayList<Reading>();var list=all.optJSONArray("readings");
        for(int i=0;list!=null&&i<list.length();i++){
            var o=list.getJSONObject(i);var before=new ArrayList<Before>();var b=o.getJSONArray("before");
            for(int j=0;j<b.length();j++){
                var x=b.getJSONObject(j);
                before.add(new Before(x.getString("what"),text(x,"name"),x.getLong("at"),x.optLong("from"),x.optInt("minutes")));
            }
            readings.add(new Reading(o.getLong("at"),o.getInt("mg_dl"),text(o,"when"),o.getString("says"),before,text(o,"id"),o.optInt("revision")));
        }
        var usual=new HashMap<String,int[]>();var trend=new HashMap<String,String>();
        var u=all.optJSONObject("usual");var t=all.optJSONObject("trend");
        if(u!=null)for(var k=u.keys();k.hasNext();){String key=k.next();var r=u.getJSONArray(key);usual.put(key,new int[]{r.getInt(0),r.getInt(1)});}
        if(t!=null)for(var k=t.keys();k.hasNext();){String key=k.next();trend.put(key,t.getString(key));}
        return new All(readings,usual,trend);
    }
    static String label(String when){
        for(var t:Glucose.Timing.values())if(Objects.equals(t.wire,when))return when==null?"Not marked":t.label;
        return "Not marked";
    }
}
