package dev.loor.night;

import android.app.*;
import android.content.*;
import android.os.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import com.samsung.android.sdk.health.data.*;
import com.samsung.android.sdk.health.data.permission.*;
import com.samsung.android.sdk.health.data.request.*;
import com.samsung.android.sdk.health.data.data.HealthDataPoint;
import com.samsung.android.sdk.health.data.data.entries.*;
import com.samsung.android.sdk.health.data.error.HealthDataException;
import org.json.*;

/** Samsung's own sleep intervals. Health Connect records are synced independently. */
enum SamsungSeries {
    OXYGEN(false), SKIN(true);
    final boolean skin;
    final String ENABLED, STATUS, label;
    final Set<Permission> READ;
    SamsungSeries(boolean skin){
        this.skin=skin;
        ENABLED=skin?"samsungSkin":"samsungSeries";
        STATUS=skin?"skinState":"seriesState";
        label=skin?"skin temperature":"oxygen";
        READ=Collections.singleton(skin?Permission.of(DataTypes.SKIN_TEMPERATURE,AccessType.READ):
            Permission.of(DataTypes.BLOOD_OXYGEN,AccessType.READ));
    }
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    boolean enabled(Context c){return OxygenJob.prefs(c).getBoolean(ENABLED,false);}
    void status(Context c,String s){OxygenJob.prefs(c).edit().putString(STATUS,s).apply();}
    static String failure(Throwable ex){
        if(ex instanceof HealthDataException e)return "Samsung error "+e.getErrorCode()+" · Check Samsung Health and Developer Mode for Data Read.";
        if(ex instanceof TimeoutException)return "Samsung took too long · Try again";
        return "Check Samsung Health, read access and Wi-Fi · "+ex.getClass().getSimpleName();
    }
    void choose(MainActivity a){
        boolean auto=OxygenJob.ready(a);
        boolean on=enabled(a);
        String manual="Choose a night";
        String detail="Send one night of Samsung Health intervals and ranges to your paired Mac.";
        String setup="Read "+label+" only. This private build needs Samsung Health developer mode for reading.";
        if(!on&&!auto)setup+=" For automatic imports, turn on sync in Settings first.";
        String[] choices=on||auto?new String[]{manual,on?"Stop auto import":"Import + auto sync"}:new String[]{manual};
        String[] hints=on||auto?new String[]{detail,on?"Keep saved readings on your Mac.":"Sync recent nights automatically over Wi-Fi."}:new String[]{detail};
        a.u.choose("Samsung "+label,choices,hints,-1,item->{
            if(item==0){
                LocalDate date=LocalDate.now();
                new DatePickerDialog(a,(picker,y,m,day)->authorize(a,LocalDate.of(y,m+1,day),false),
                    date.getYear(),date.getMonthValue()-1,date.getDayOfMonth()).show();
            }else if(on)OxygenJob.prefs(a).edit().remove(ENABLED).remove(STATUS).apply();
            else authorize(a,LocalDate.now(),true);
        },setup);
    }
    private void authorize(MainActivity a,LocalDate day,boolean auto){
        Context c=a.getApplicationContext();
        ZoneId zone=ZoneId.systemDefault();
        long from=day.minusDays(1).atTime(18,0).atZone(zone).toInstant().toEpochMilli();
        long to=Math.min(System.currentTimeMillis(),day.atTime(12,0).atZone(zone).toInstant().toEpochMilli());
        if(from>=to){status(c,"Choose a past night");return;}
        status(c,"Checking Samsung read permission…");
        try{
            HealthDataStore store=HealthDataService.getStore(c);
            store.getGrantedPermissionsAsync(READ).setCallback(a.getMainExecutor(),granted->{
                if(a.isFinishing()||a.isDestroyed())return;
                if(granted.containsAll(READ))start(c,from,to,auto);
                else try{
                    store.requestPermissionsAsync(READ,a).setCallback(a.getMainExecutor(),p->{
                        if(p.containsAll(READ))start(c,from,to,auto);
                        else status(c,"Samsung "+label+" read access declined");
                    },err->status(c,failure(err)));
                }catch(RuntimeException|LinkageError e){status(c,failure(e));}
            },err->status(c,failure(err)));
        }catch(RuntimeException|LinkageError e){status(c,failure(e));}
    }
    private void start(Context c,long from,long to,boolean auto){
        if(auto)OxygenJob.prefs(c).edit().putBoolean(ENABLED,true).apply();
        status(c,"Reading "+label+" intervals…");
        worker.execute(()->{
            try{status(c,read(c,new SyncWindow(from,to),false));}
            catch(Exception|LinkageError e){status(c,failure(e));}
        });
    }
    Object value(float v){return Float.isFinite(v)&&v>0&&v<=(skin?60:100)?v:JSONObject.NULL;}
    private boolean add(Map<Long,JSONArray> rows,SyncWindow w,Instant start,Instant end,float level,float min,float max) throws JSONException{
        long a=start.toEpochMilli(),z=end.toEpochMilli();
        if(a<w.start||a>=w.end||z>w.end)return true;
        if(z<=a||value(level)==JSONObject.NULL)return false;
        rows.put(a,new JSONArray().put(a).put(z).put(level)
            .put(min>level?JSONObject.NULL:value(min)).put(max<level?JSONObject.NULL:value(max)));
        return true;
    }
    String read(Context c,SyncWindow w,boolean scheduled)throws Exception{
        HealthDataStore store=HealthDataService.getStore(c);
        if(!store.getGrantedPermissionsAsync(READ).get(12,TimeUnit.SECONDS).containsAll(READ))
            return "Allow Samsung "+label+" read access";
        Map<Long,JSONArray> samples=new TreeMap<>();
        String token=null;
        Set<String> seen=new HashSet<>();
        int records=0,invalid=0;
        do{
            if(scheduled&&(!enabled(c)||!OxygenJob.ready(c)))return "Automatic import off";
            var b=(skin?DataTypes.SKIN_TEMPERATURE.getReadDataRequestBuilder():DataTypes.BLOOD_OXYGEN.getReadDataRequestBuilder())
                .setInstantTimeFilter(InstantTimeFilter.of(Instant.ofEpochMilli(w.start),Instant.ofEpochMilli(w.end)))
                .setPageSize(50);
            if(token!=null)b.setPageToken(token);
            var page=store.readDataAsync(b.build()).get(25,TimeUnit.SECONDS);
            for(HealthDataPoint item:page.getDataList()){
                String source=item.getDataSource().getAppId();
                if(!OxygenReader.SOURCE.equals(source)&&!"com.samsung.android.wear.shealth".equals(source))continue;
                records++;
                if(skin){
                    List<SkinTemperature> series=item.getValue(DataType.SkinTemperatureType.SERIES_DATA);
                    if(series!=null)for(SkinTemperature o:series){
                        if(!add(samples,w,o.getStartTime(),o.getEndTime(),o.getSkinTemperature(),o.getMin(),o.getMax()))invalid++;
                    }
                }else{
                    List<OxygenSaturation> series=item.getValue(DataType.BloodOxygenType.SERIES_DATA);
                    if(series!=null)for(OxygenSaturation o:series){
                        if(!add(samples,w,o.getStartTime(),o.getEndTime(),o.getOxygenSaturation(),o.getMin(),o.getMax()))invalid++;
                    }
                }
            }
            token=page.getPageToken();
            if(token!=null&&!token.isEmpty()&&!seen.add(token))throw new IllegalStateException("Page repeated");
        }while(token!=null&&!token.isEmpty());
        String date=Instant.ofEpochMilli(w.start).atZone(ZoneId.systemDefault()).toLocalDate().plusDays(1).toString();
        if(samples.isEmpty())return date+(records==0?" · No Samsung "+label+" records":" · No usable interval series in "+records+" records");
        JSONArray rows=new JSONArray();
        for(JSONArray row:samples.values())rows.put(row);
        String key=(skin?"skinseries.":"series.")+w.start;
        String hash=android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
                .digest(rows.toString().getBytes(StandardCharsets.UTF_8)),android.util.Base64.NO_WRAP);
        if(scheduled&&(!enabled(c)||!OxygenJob.ready(c)))return "Automatic import off";
        if(!scheduled||!hash.equals(OxygenJob.prefs(c).getString(key,""))){
            byte[] msg=new JSONObject().put("kind",skin?"skin-series-v1":"oxygen-series-v1").put("start",w.start).put("end",w.end)
                .put("records",rows).toString().getBytes(StandardCharsets.UTF_8);
            Push.sendPreview(c,msg);
            OxygenJob.prefs(c).edit().putString(key,hash).apply();
        }
        return date+" · Mac saved "+rows.length()+" intervals"+(invalid>0?" · "+invalid+" skipped":"");
    }
}
