package dev.loor.night;

import android.content.Context;
import android.health.connect.*;
import android.health.connect.datatypes.*;
import android.os.*;
import org.json.*;
import java.time.Instant;
import java.util.*;
import java.util.function.*;

/** Separate opt-in. Only Samsung records inside this sync window, no notes or device IDs. */
@android.annotation.TargetApi(34)
final class Extras {
    static final String[] types={"stage","hrv","respiration","temperature"};
    static final String[] names={"Sleep stages","Heart rate variability","Respiratory rate","Skin temperature changes"};
    static final String[] suffix={"SLEEP","HEART_RATE_VARIABILITY","RESPIRATORY_RATE","SKIN_TEMPERATURE"};
    static int size(){return Build.VERSION.SDK_INT>=35?4:3;}
    static String permission(int i){return "android.permission.health.READ_"+suffix[i];}
    static boolean active(Context c,int i){
        return OxygenJob.ready(c)&&OxygenJob.prefs(c).getBoolean(types[i],false)&&OxygenJob.allowed(c,permission(i));
    }
    static final String[] stages={"unknown","awake","sleep","awake","light","deep","REM","awake"};
    static void fetch(Context c,int i,SyncWindow w,Consumer<JSONArray> done){
        try{
            if(i==0)page(c,i,w,SleepSessionRecord.class,new JSONArray(),-1,new HashSet<>(),done);
            if(i==1)page(c,i,w,HeartRateVariabilityRmssdRecord.class,new JSONArray(),-1,new HashSet<>(),done);
            if(i==2)page(c,i,w,RespiratoryRateRecord.class,new JSONArray(),-1,new HashSet<>(),done);
            if(i==3 && Build.VERSION.SDK_INT>=35)page(c,i,w,SkinTemperatureRecord.class,new JSONArray(),-1,new HashSet<>(),done);
        }catch(RuntimeException ex){done.accept(null);}
    }
    static void point(JSONArray rows,SyncWindow w,Instant t,double v)throws JSONException{
        long ms=t.toEpochMilli();
        if(w.start<=ms && ms<w.end && Double.isFinite(v))rows.put(new JSONArray().put(ms).put(v));
    }
    private static <T extends android.health.connect.datatypes.Record> void page(Context c,int i,SyncWindow w,Class<T> type,
        JSONArray rows,long token,Set<Long> seen,Consumer<JSONArray> done){
        if(!active(c,i)||!seen.add(token)){done.accept(null);return;}
        ReadRecordsRequestUsingFilters.Builder<T> req=new ReadRecordsRequestUsingFilters.Builder<>(type)
            .addDataOrigins(new DataOrigin.Builder().setPackageName(OxygenReader.SOURCE).build())
            .setTimeRangeFilter(new TimeInstantRangeFilter.Builder().setStartTime(Instant.ofEpochMilli(w.start))
                .setEndTime(Instant.ofEpochMilli(w.end)).build()).setPageSize(1000);
        if(token!=-1)req.setPageToken(token);
        c.getSystemService(HealthConnectManager.class).readRecords(req.build(),c.getMainExecutor(),
            new OutcomeReceiver<ReadRecordsResponse<T>,HealthConnectException>(){
            public void onError(HealthConnectException e){done.accept(null);}
            public void onResult(ReadRecordsResponse<T> response){
                try{
                    for(T r:response.getRecords()){
                        if(!r.getMetadata().getDataOrigin().getPackageName().equals(OxygenReader.SOURCE))continue;
                        if(r instanceof SleepSessionRecord sleep){
                            for(SleepSessionRecord.Stage s:sleep.getStages()){
                                long a=Math.max(w.start,s.getStartTime().toEpochMilli()),b=Math.min(w.end,s.getEndTime().toEpochMilli());
                                int n=s.getType();
                                if(a<b)rows.put(new JSONArray().put(a).put(n>=0&&n<stages.length?stages[n]:"unknown").put(b));
                            }
                        }else if(r instanceof HeartRateVariabilityRmssdRecord h)point(rows,w,h.getTime(),h.getHeartRateVariabilityMillis());
                        else if(r instanceof RespiratoryRateRecord rr)point(rows,w,rr.getTime(),rr.getRate());
                        else if(Build.VERSION.SDK_INT>=35 && r instanceof SkinTemperatureRecord skin)
                            for(SkinTemperatureRecord.Delta d:skin.getDeltas())point(rows,w,d.getTime(),d.getDelta().getInCelsius());
                    }
                    if(response.getNextPageToken()!=-1){
                        page(c,i,w,type,rows,response.getNextPageToken(),seen,done);return;
                    }
                }catch(Exception ex){done.accept(null);return;}
                done.accept(rows);
            }
        });
    }
}
