package dev.loor.night;

import android.content.*;

/** The newest reading of each kind, for the Today screen. The history lives on the Mac, which fills in what this phone no longer has. */
final class Latest {
    record Reading(long at,String value){}
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("latest",0);}

    static synchronized void note(Context c,String kind,long at,String value){
        var p=prefs(c);
        if(at>=p.getLong(kind+".at",0))p.edit().putLong(kind+".at",at).putString(kind,value).apply();
    }
    static Reading get(Context c,String kind){
        var p=prefs(c);String value=p.getString(kind,null);
        return value==null?null:new Reading(p.getLong(kind+".at",0),value);
    }
    static Reading weight(Context c){
        var last=ScaleStore.get(c).accepted();
        var mac=get(c,"weight");
        if(last==null&&mac==null)return null;
        boolean own=mac==null||last!=null&&last.at()>=mac.at();
        double kg=own?last.weight()/100.0:Double.parseDouble(mac.value());
        return new Reading(own?last.at():mac.at(),String.format(java.util.Locale.US,"%.1f",pounds(c)?kg*2.20462262:kg));
    }

    private static final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
    private static long asked;
    /** Ask the paired Mac for its newest readings. Offline or an older Mac app: keep what is here. */
    static synchronized void refresh(Context context){
        Context c=context.getApplicationContext();
        long now=android.os.SystemClock.elapsedRealtime();
        if(PhoneHost.LOCAL)return;
        if(asked>0&&now-asked<30000||!c.getSharedPreferences("mac",0).contains("token"))return;
        asked=now;
        worker.execute(()->{
            try{
                Push.connected(c,(socket,out)->{
                    out.write("{\"latest\":true}\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));out.flush();
                    var line=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),
                        java.nio.charset.StandardCharsets.US_ASCII)).readLine();
                    if(line==null)return;
                    accept(c,line);
                });
            }catch(Exception ignored){
                // Never print a reading or include it in an error message.
            }
        });
    }
    static void accept(Context c,String line)throws org.json.JSONException{
        var all=new org.json.JSONObject(line);
        var r=all.optJSONObject("glucose");
        if(r!=null)note(c,"glucose",r.getLong("at"),Integer.toString(r.getInt("mg_dl")));
        r=all.optJSONObject("pressure");
        if(r!=null)note(c,"pressure",r.getLong("at"),r.getInt("systolic")+"/"+r.getInt("diastolic"));
        r=all.optJSONObject("weight");
        if(r!=null)note(c,"weight",r.getLong("at"),Double.toString(r.getDouble("kg")));
    }
    /** Hundredths of a kilogram, in the unit the owner's scale shows. */
    static String mass(Context c,int weight){
        boolean lb=pounds(c);
        return String.format(java.util.Locale.getDefault(),"%.1f %s",weight/100.0*(lb?2.20462262:1),lb?"lb":"kg");
    }
    static boolean pounds(Context c){return ScaleService.prefs(c).getInt("display",1)==2;}

    /** For narrow columns: the time today, then the day. The full moment belongs in the spoken label. */
    static String shortWhen(Context c,long at){
        var zone=java.time.ZoneId.systemDefault();
        var day=java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate();
        long ago=java.time.temporal.ChronoUnit.DAYS.between(day,java.time.LocalDate.now(zone));
        return ago==0?android.text.format.DateFormat.getTimeFormat(c).format(new java.util.Date(at)):ago==1?"Yesterday":
            android.text.format.DateUtils.formatDateTime(c,at,android.text.format.DateUtils.FORMAT_SHOW_DATE|android.text.format.DateUtils.FORMAT_ABBREV_MONTH|android.text.format.DateUtils.FORMAT_NO_YEAR);
    }
    static String when(Context c,long at){
        var zone=java.time.ZoneId.systemDefault();
        var day=java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate();
        long ago=java.time.temporal.ChronoUnit.DAYS.between(day,java.time.LocalDate.now(zone));
        String time=android.text.format.DateFormat.getTimeFormat(c).format(new java.util.Date(at));
        return ago==0?"Today, "+time:ago==1?"Yesterday, "+time:
            android.text.format.DateUtils.formatDateTime(c,at,android.text.format.DateUtils.FORMAT_SHOW_DATE|android.text.format.DateUtils.FORMAT_ABBREV_MONTH);
    }
}
