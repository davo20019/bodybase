package dev.loor.night;

import android.content.*;

/** The newest reading of each kind, kept on this phone for the Today screen. The history lives on the Mac. */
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
        if(last==null)return null;
        double shown=pounds(c)?last.weight()/100.0*2.20462262:last.weight()/100.0;
        return new Reading(last.at(),String.format(java.util.Locale.US,"%.1f",shown));
    }
    static boolean pounds(Context c){return ScaleService.prefs(c).getInt("display",1)==2;}

    static String when(Context c,long at){
        var zone=java.time.ZoneId.systemDefault();
        var day=java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate();
        long ago=java.time.temporal.ChronoUnit.DAYS.between(day,java.time.LocalDate.now(zone));
        String time=android.text.format.DateFormat.getTimeFormat(c).format(new java.util.Date(at));
        return ago==0?"Today, "+time:ago==1?"Yesterday, "+time:
            android.text.format.DateUtils.formatDateTime(c,at,android.text.format.DateUtils.FORMAT_SHOW_DATE|android.text.format.DateUtils.FORMAT_ABBREV_MONTH);
    }
}
