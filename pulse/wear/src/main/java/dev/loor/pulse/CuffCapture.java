package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import dev.loor.brand.WatchPipe;
import java.util.*;
import org.json.*;

/** A bounded foreground measurement. No ongoing session is ever stopped to start this one. */
public final class CuffCapture extends Activity implements BeatSink,SensorEventListener {
    private static CuffCapture current;
    private static final String EXTRA="com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final StringBuilder rows=new StringBuilder();
    private SensorManager sensors;
    private NightBeats beats;
    private String key;
    private long epoch,origin,trip=-1,offset;
    private int ib,ppg,motion;
    private boolean ending,started,requested,truncated;
    private TextView status,timer,hint;
    private Look.Menu menu;
    private long deadline;
    private Button cancel;
    private Intent next;

    static void dispatch(Activity a,String action,String key){
        if(!action.equals("prepare")){
            if(current!=null&&key.equals(current.key))current.end(action.equals("finish"));
            return;
        }
        if(current!=null||DirectActivity.busy||PulseService.active!=null
                ||a.getSystemService(KeyguardManager.class).isDeviceLocked()){
            Toast.makeText(a,"Unlock watch and finish other recordings first",Toast.LENGTH_SHORT).show();
            return;
        }
        a.startActivity(new Intent(a,CuffCapture.class).putExtra("key",key));
    }

    static boolean defer(Intent capture){
        if(current==null||!current.ending)return false;
        current.next=capture;
        return true;
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        key=getIntent().getStringExtra("key");
        if(state!=null||key==null||current!=null||DirectActivity.busy||PulseService.active!=null||!Look.toPhone(this)){
            finish();return;
        }
        current=this;DirectActivity.busy=true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_SECURE);
        menu=new Look.Menu(this);
        menu.fixed();
        setContentView(menu.scroll);
        status=menu.cap("Preparing sensors…",Look.INK);
        timer=menu.line("3:00",Look.GLASS,34);
        hint=menu.body("Cuff check");
        deadline=SystemClock.elapsedRealtime()+180000;
        menu.progress(1);
        cancel=menu.button("Cancel",false,()->end(false));
        main.postDelayed(()->end(false,"Timed out"),180000);
        var needed=new ArrayList<String>();
        if(BuildConfig.HAS_SAMSUNG){
            for(String p:new String[]{NightSchedule.HEART,EXTRA})
                if(!NightSchedule.allowed(this,p))needed.add(p);
        }
        if(needed.isEmpty())begin();
        else {requested=true;requestPermissions(needed.toArray(new String[0]),71);}
    }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] grants){
        super.onRequestPermissionsResult(code,names,grants);
        if(code==71){requested=false;begin();}
    }
    private void begin(){
        if(ending||current!=this||started)return;
        started=true;
        epoch=System.currentTimeMillis();origin=SystemClock.elapsedRealtimeNanos();
        sensors=getSystemService(SensorManager.class);
        for(int kind:new int[]{Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT}){
            Sensor s=sensors.getDefaultSensor(kind);
            if(s!=null)try{sensors.registerListener(this,s,40000,main);}catch(RuntimeException ignored){}
        }
        if(BuildConfig.HAS_SAMSUNG){
            beats=new NightBeats(this,this,NightSchedule.allowed(this,NightSchedule.HEART),false);
            if(NightSchedule.allowed(this,EXTRA))beats.startOptical();
            beats.connect();
        }
        var prefs=getSharedPreferences("mac",0);
        String cert=prefs.getString("cert",""),token=prefs.getString("token","");
        new Thread(()->{
            var link=PhoneRadio.open(getApplicationContext(),WatchPipe.STREAM,cert,token,true);
            if(link==null)return;
            try{link.socket().close();}catch(Exception ignored){}
            main.post(()->{if(current==this){offset=link.offset();trip=link.trip();}});
        },"cuff-time").start();
        main.postDelayed(this::update,1000);
    }
    private void update(){
        if(ending||current!=this)return;
        long age=(SystemClock.elapsedRealtimeNanos()-origin)/1000000;
        boolean ready=motion>0&&(ib>0||ppg>0);
        String phase=ready?"Ready":age<10000?"Preparing…":motion>0?"Motion only":"No motion signal";
        status.setText(phase);
        hint.setText(ready||age>=10000&&motion>0?"Continue on phone":"Cuff check");
        long left=Math.max(0,deadline-SystemClock.elapsedRealtime());
        timer.setText(WorkoutScreen.clock((left+999)/1000));
        menu.progress(left/180000f);
        main.postDelayed(this::update,1000);
    }
    private boolean append(long ns,int index,Object data){
        if(ns<0||ns>181000000000L||current!=this)return false;
        if(rows.length()>860000){truncated=true;return false;}
        rows.append(ns).append(' ').append(index).append(' ').append(data).append('\n');return true;
    }
    public void onSensorChanged(SensorEvent e){
        if(ending)return;
        if(e.sensor.getType()==Sensor.TYPE_ACCELEROMETER){
            if(append(e.timestamp-origin,0,e.accuracy+" "+e.values[0]+" "+e.values[1]+" "+e.values[2]))motion++;
        }else append(e.timestamp-origin,1,e.accuracy+" "+e.values[0]);
    }
    public void onAccuracyChanged(Sensor s,int accuracy){}
    public boolean optical(long t,int quality,Integer green){
        if(green==null||!append((t-epoch)*1000000,3,quality+" "+green))return false;
        if(quality==0)ppg++;
        return true;
    }
    public boolean skin(long t,int q,float wrist,float ambient){return false;}
    public void batch(long first,long last){append((first-epoch)*1000000,-4,"0 "+(last-epoch));}
    public boolean beat(long t,StringBuilder line){
        if(!append((t-epoch)*1000000,2,line))return false;
        if(line.toString().startsWith("1 "))ib++;
        return true;
    }
    private void end(boolean save){end(save,"Canceled");}
    private void end(boolean save,String reason){
        if(ending||current!=this)return;
        ending=true;
        cancel.setEnabled(false);
        timer.setText("");hint.setText("");
        status.setText(save?"Saving…":reason);
        if(sensors!=null)sensors.unregisterListener(this);
        long elapsed=SystemClock.elapsedRealtimeNanos()-origin;
        if(!save||!started){result(save?"Could not save":reason);return;}
        if(beats==null)write(elapsed);
        else beats.end(epoch+elapsed/1000000,()->write(elapsed));
    }
    private void write(long elapsed){
        if(current!=this)return;
        String data=rows.toString()+elapsed+" -2 0 1\n";
        long uncertainty=trip<0||Math.abs(System.currentTimeMillis()-epoch-(SystemClock.elapsedRealtimeNanos()-origin)/1000000)>500
            ?-1:trip/2+2;
        WatchApp.disk.execute(()->{
            try{
                var channels=new JSONArray();
                int[] ids={1,34,91000,91004};
                String[] types={"android.sensor.accelerometer","android.sensor.low_latency_offbody_detect",
                    "samsung.sdk.heart","samsung.sdk.ppg.green"};
                for(int i=0;i<ids.length;i++)
                    channels.put(new JSONObject().put("id",ids[i]).put("name",types[i]).put("type",types[i]));
                var timing=new JSONObject().put("originNs",origin).put("elapsedNs",elapsed).put("tripMs",trip)
                    .put("offsetMs",offset).put("uncertaintyMs",uncertainty).put("truncated",truncated);
                DirectStore.lab(this,epoch,channels,data,key,timing);
            }catch(Exception ex){
                main.post(()->result("Could not save cuff session"));
                return;
            }
            main.post(()->result("✓ Saved on watch"));
        });
    }
    private void result(String text){
        if(current!=this)return;
        status.setText(text);
        Toast.makeText(getApplicationContext(),text,Toast.LENGTH_SHORT).show();
        release();
    }
    private void release(){
        if(current!=this)return;
        if(beats!=null)beats.stop();
        if(sensors!=null)sensors.unregisterListener(this);
        main.removeCallbacksAndMessages(null);
        current=null;DirectActivity.busy=false;
        if(next!=null&&!getSystemService(KeyguardManager.class).isDeviceLocked())
            try{startActivity(next);}catch(RuntimeException ignored){}
        finish();
    }
    @Override protected void onStop(){
        if(!requested&&!ending&&current==this)end(false);
        super.onStop();
    }
    @Override protected void onDestroy(){
        if(current==this)release();
        super.onDestroy();
    }
}
