package dev.loor.night;

import android.app.AppOpsManager;
import android.app.usage.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.json.*;

/** Off until its owner turns it on. Reads which apps were open and for how long, never what was in them. */
final class UsageLog {
    private static final int DAYS=7;
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("phone_use",0);}
    static boolean enabled(Context c){return prefs(c).getBoolean("enabled",false);}
    static boolean allowed(Context c){
        int mode=c.getSystemService(AppOpsManager.class).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),c.getPackageName());
        return mode==AppOpsManager.MODE_ALLOWED||mode==AppOpsManager.MODE_DEFAULT
            &&c.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS)==PackageManager.PERMISSION_GRANTED;
    }
    static boolean paired(Context c){return PhoneHost.LOCAL||c.getSharedPreferences("mac",0).contains("token");}
    static boolean ready(Context c){return enabled(c)&&allowed(c)&&paired(c);}
    /** Something is owed to the Mac even after this is turned off. */
    static boolean owes(Context c){return paired(c)&&(prefs(c).getBoolean("erase",false)||!names(c,"forget").isEmpty());}

    static Set<String> names(Context c,String key){return new TreeSet<>(prefs(c).getStringSet(key,Set.of()));}
    static void enable(Context c){prefs(c).edit().putBoolean("enabled",true).apply();UsageJob.plan(c);}
    static void disable(Context c,boolean erase){
        var edit=prefs(c).edit().putBoolean("enabled",false);
        for(String key:prefs(c).getAll().keySet())if(key.startsWith("sent."))edit.remove(key);
        if(erase)edit.putBoolean("erase",true).remove("forget");
        edit.commit();UsageJob.plan(c);
    }
    static void hide(Context c,String app){
        Set<String> hidden=names(c,"hidden"),forget=names(c,"forget");hidden.add(app);forget.add(app);
        prefs(c).edit().putStringSet("hidden",hidden).putStringSet("forget",forget).commit();UsageJob.now(c);
    }
    static void show(Context c,Set<String> keepHidden){
        Set<String> forget=names(c,"forget");forget.retainAll(keepHidden);
        prefs(c).edit().putStringSet("hidden",keepHidden).putStringSet("forget",forget).commit();
    }

    record Day(LocalDate date,long start,long end,long until,int unlocks,List<UsageMath.Use> uses){}
    /** Oldest first. Skip a day whose beginning Android has already dropped. */
    static List<Day> days(Context c,int back){
        long now=System.currentTimeMillis();
        ZoneId zone=ZoneId.systemDefault();LocalDate today=LocalDate.now(zone);
        var events=new ArrayList<UsageMath.Event>();
        UsageEvents found=c.getSystemService(UsageStatsManager.class).queryEvents(today.minusDays(back+1).atStartOfDay(zone).toInstant().toEpochMilli(),now);
        var e=new UsageEvents.Event();
        while(found!=null&&found.hasNextEvent()){
            found.getNextEvent(e);
            events.add(new UsageMath.Event(e.getEventType(),String.valueOf(e.getPackageName()),String.valueOf(e.getClassName()),e.getTimeStamp()));
        }
        var out=new ArrayList<Day>();
        if(events.isEmpty())return out;
        boolean lit=c.getSystemService(PowerManager.class).isInteractive();
        var all=UsageMath.uses(events,homes(c),lit?now:-1);
        for(int i=back;i>=0;i--){
            LocalDate day=today.minusDays(i);
            long start=day.atStartOfDay(zone).toInstant().toEpochMilli(),end=day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            if(start<events.get(0).at()&&i>0||start>=now)continue;
            long until=Math.min(now,end);
            out.add(new Day(day,start,end,until,UsageMath.unlocks(events,start,until),UsageMath.clip(all,start,until)));
        }
        return out;
    }
    private static Set<String> homes(Context c){
        var out=new HashSet<String>();out.add("com.android.systemui");
        for(var r:c.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0))
            // Settings offers an empty home screen for the first seconds after a restart.
            if(!r.activityInfo.packageName.equals("com.android.settings"))out.add(r.activityInfo.packageName);
        return out;
    }
    static String label(Context c,String app){
        try{
            var pm=c.getPackageManager();
            String name=pm.getApplicationLabel(pm.getApplicationInfo(app,0)).toString().replaceAll("[\\p{C}\\p{Z}]+"," ").trim();
            if(name.length()>80)name=name.substring(0,80).trim();
            return name.isEmpty()?app:name;
        }catch(PackageManager.NameNotFoundException e){return app;}
    }
    private static byte[] encode(Context c,Day day,Set<String> hidden)throws JSONException {
        var apps=new JSONArray();var uses=new JSONArray();var place=new HashMap<String,Integer>();
        for(var u:day.uses()){
            if(hidden.contains(u.app())||!u.app().matches("[A-Za-z0-9._]{1,255}"))place.put(u.app(),-1);
            if(!place.containsKey(u.app())){
                place.put(u.app(),apps.length());apps.put(new JSONArray().put(u.app()).put(label(c,u.app())));
            }
            uses.put(new JSONArray().put(place.get(u.app())).put(u.from()).put(u.to()));
        }
        return new JSONObject().put("kind","phone-use-v1").put("day",day.date().toString()).put("start",day.start()).put("end",day.end())
            .put("until",day.until()).put("unlocks",day.unlocks()).put("apps",apps).put("uses",uses).toString().getBytes(StandardCharsets.UTF_8);
    }
    /** Removals go first, so a name the owner hid never outlives the next delivery. */
    static synchronized void send(Context c)throws Exception {
        var p=prefs(c);
        if(p.getBoolean("erase",false)){
            Push.sendPreview(c,forget(null));p.edit().remove("erase").commit();
        }
        Set<String> gone=names(c,"forget");
        if(!gone.isEmpty()){
            Push.sendPreview(c,forget(gone));
            Set<String> left=names(c,"forget");left.removeAll(gone);p.edit().putStringSet("forget",left).commit();
        }
        if(!ready(c))return;
        for(Day day:days(c,DAYS)){
            String key="sent."+day.date();
            if(p.getBoolean(key,false)||day.until()-day.start()<60000)continue;
            Set<String> hidden=names(c,"hidden");
            if(!enabled(c))return;
            Push.sendPreview(c,encode(c,day,hidden));
            if(day.until()==day.end()&&enabled(c))p.edit().putBoolean(key,true).apply();
        }
        var edit=p.edit().putLong("saved",System.currentTimeMillis());
        for(String key:p.getAll().keySet())
            if(key.startsWith("sent.")&&LocalDate.parse(key.substring(5)).isBefore(LocalDate.now().minusDays(DAYS+3)))edit.remove(key);
        edit.apply();
    }
    private static byte[] forget(Set<String> apps)throws JSONException {
        return new JSONObject().put("kind","phone-use-forget-v1").put("packages",apps==null?JSONObject.NULL:new JSONArray(apps))
            .toString().getBytes(StandardCharsets.UTF_8);
    }
    static String time(long ms){
        long min=Math.round(ms/60000.0);
        return min<1?"Under a minute":min<60?min+" min":min/60+" h "+min%60+" min";
    }
}
