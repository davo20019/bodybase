package dev.loor.night;
import android.content.Context;
import android.content.pm.PackageManager;
import android.health.connect.*;
import android.health.connect.datatypes.*;
import android.os.OutcomeReceiver;
import java.time.Instant;
import java.util.*;
import org.json.*;
import java.nio.charset.StandardCharsets;

@android.annotation.TargetApi(34)
final class OxygenReader {
    static final String SOURCE="com.sec.android.app.shealth";
    static final String READ="android.permission.health.READ_OXYGEN_SATURATION";
    static final String BACKGROUND="android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND";
    static final class Point {
        final long ms;final double pct;
        Point(long ms,double pct){this.ms=ms;this.pct=pct;}
    }
    interface Callback { void complete(List<Point> result); }
    final Context context;
    final Instant from,to;
    final Callback callback;
    final ArrayList<Point> points=new ArrayList<>();
    final HashSet<String> seen=new HashSet<>();
    final HashSet<Long> pages=new HashSet<>();
    OxygenReader(Context c,Instant a,Instant b,Callback cb){
        context=c.getApplicationContext();from=a;to=b;callback=cb;
    }
    void read(){page(-1);}
    private void page(long token){
        try{
            HealthConnectManager hc=context.getSystemService(HealthConnectManager.class);
            if(hc==null || !pages.add(token) || context.checkSelfPermission(READ)!=PackageManager.PERMISSION_GRANTED){
                callback.complete(null);return;
            }
            ReadRecordsRequestUsingFilters.Builder<OxygenSaturationRecord> builder=
                new ReadRecordsRequestUsingFilters.Builder<>(OxygenSaturationRecord.class)
                .addDataOrigins(new DataOrigin.Builder().setPackageName(SOURCE).build())
                .setTimeRangeFilter(new TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(to).build())
                .setPageSize(1000);
            if(token!=-1)builder.setPageToken(token);
            hc.readRecords(builder.build(),context.getMainExecutor(),new OutcomeReceiver<ReadRecordsResponse<OxygenSaturationRecord>,HealthConnectException>(){
                public void onError(HealthConnectException ex){callback.complete(null);}
                public void onResult(ReadRecordsResponse<OxygenSaturationRecord> result){
                    for(OxygenSaturationRecord r:result.getRecords()){
                        Instant t=r.getTime();Metadata meta=r.getMetadata();
                        if(!SOURCE.equals(meta.getDataOrigin().getPackageName()) || t.isBefore(from)||!t.isBefore(to))continue;
                        if(seen.add(meta.getId()))points.add(new Point(t.toEpochMilli(),r.getPercentage().getValue()));
                    }
                    if(result.getNextPageToken()!=-1){page(result.getNextPageToken());return;}
                    points.sort(Comparator.comparingLong((Point p)->p.ms).thenComparingDouble(p->p.pct));
                    callback.complete(points);
                }
            });
        }catch(RuntimeException ex){callback.complete(null);}
    }
    static byte[] encode(long start,long end,List<Point> points)throws JSONException{
        JSONArray data=new JSONArray();
        for(Point p:points)data.put(new JSONArray().put(p.ms).put(p.pct));
        return new JSONObject().put("kind","oxygen-v1").put("source",SOURCE).put("start",start)
            .put("end",end).put("records",data).toString().getBytes(StandardCharsets.UTF_8);
    }
}
