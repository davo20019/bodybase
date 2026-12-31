package dev.loor.pulse;

import android.app.Activity;
import android.hardware.*;
import android.os.*;
import android.view.*;
import android.widget.TextView;
import dev.loor.brand.Digits;
import java.util.*;
import org.json.JSONObject;

public final class StrengthActivity extends Activity implements SensorEventListener {
    private Look.Menu menu;
    private SensorManager sensors;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Map<String,double[]> examples=new HashMap<>();
    private JSONObject set;
    private StrengthMotion motion;
    private Digits count;
    private TextView detail;
    private boolean counting,remember,resumable;
    private int amount,correction;
    private long began,prepDeadline;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        menu=new Look.Menu(this);
        setContentView(menu.scroll);
        sensors=getSystemService(SensorManager.class);
        var patterns=getSharedPreferences("strength-patterns",0);
        for(var item:patterns.getAll().entrySet()){
            try{
                var values=new org.json.JSONArray(item.getValue().toString());
                if(values.length()!=6)continue;
                double[] example=new double[6];
                for(int i=0;i<6;i++)example[i]=values.getDouble(i);
                examples.put(item.getKey(),example);
            }catch(org.json.JSONException ignored){}
        }
        load();
    }
    private void load(){exchange("current");}

    private void exchange(String message){
        boolean saving=!message.equals("current");
        menu.clear();menu.fixed();menu.title("Strength");
        menu.body(saving?"Saving on phone…":"Checking phone…");
        new Thread(()->{
            JSONObject data=null;
            try{data=StrengthLink.request(getApplicationContext(),message);}catch(Exception ignored){}
            JSONObject result=data;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                if(result==null){
                    notice(saving?"Check the phone before retrying. The set may have saved.":
                        "Check Bluetooth or Wi-Fi and turn on Receive watch data on the phone.");
                    return;
                }
                switch(result.optString("status")){
                    case "ready" -> {
                        set=result;
                        prepDeadline=SystemClock.elapsedRealtime()+Math.max(0,set.optInt("rest"))*1000L;
                        prompt();
                    }
                    case "saved" -> {
                        if(amount==motion.reps && motion.features()!=null){
                            String name=set.optString("name");
                            double[] features=motion.features();
                            examples.put(name,features);
                            if(remember){
                                var values=new org.json.JSONArray();
                                for(double v:features)values.put(Double.valueOf(v));
                                getSharedPreferences("strength-patterns",0).edit().putString(name,values.toString()).apply();
                            }
                        }
                        Look.complete(menu.scroll);
                        menu.clear();menu.fixed();menu.title("✓ Set saved");
                        var next=menu.body("Checking next set…");
                        rest(result.optInt("rest"));
                        menu.pair("Next",this::load,"Close",this::finish);
                        new Thread(()->{
                            JSONObject current=null;
                            try{current=StrengthLink.request(getApplicationContext(),"current");}catch(Exception ignored){}
                            String label=current!=null&&"ready".equals(current.optString("status"))
                                ?"Next · "+current.optString("name"):"Check phone";
                            runOnUiThread(()->{if(next.getParent()!=null)next.setText(label);});
                        },"Next exercise").start();
                    }
                    case "changed" -> notice("The set changed on the phone. Check it before continuing.");
                    default -> notice("Start a strength session on the phone. Timed holds and finishing are on the phone.");
                }
            });
        },"Strength link").start();
    }
    private void rest(int seconds){
        long duration=Math.max(0,seconds)*1000L;
        long deadline=SystemClock.elapsedRealtime()+duration;
        var timer=menu.readout("","Rest");
        updateRest(deadline,timer);
    }
    private void updateRest(long deadline,Digits timer){
        if(timer.getParent()==null)return;
        long left=Math.max(0,deadline-SystemClock.elapsedRealtime());
        String value=WorkoutScreen.clock((left+999)/1000);
        timer.set(value);
        timer.setContentDescription("Rest "+value);
        if(left>0)main.postDelayed(()->updateRest(deadline,timer),Math.min(left,1000));
        else if(hasWindowFocus())Look.complete(timer);
    }
    private void notice(String message){
        Look.error(menu.scroll);
        menu.clear();menu.fixed();menu.title("Strength");menu.body(message);
        menu.pair("Retry",this::load,"Close",this::finish);
    }
    private void prompt(){
        menu.clear();menu.fixed();
        menu.cap(set.optString("name"),Look.INK);
        String unit=set.optString("each").isBlank()?" reps":"/side";
        int seconds=set.optInt("rest");
        menu.cap("Set "+set.optInt("number")+(seconds>0?" · "+set.optInt("goal")+unit:""),Look.SOFT);
        if(seconds>0)updateRest(prepDeadline,menu.lineTimer());
        else menu.line(set.optInt("goal")+unit,Look.GLASS,22);
        menu.pair("Start",()->begin(false),"Manual",this::manual);
        if(!examples.isEmpty())options(this::patterns);
    }
    private void options(Runnable action){
        var key=menu.key("•••",false,action);
        key.setContentDescription("More options");
        menu.row(48,key);
    }
    private void patterns(){
        menu.clear();menu.fixed();
        menu.title("Motion patterns");
        menu.single("Forget patterns",false,()->{
            examples.clear();
            getSharedPreferences("strength-patterns",0).edit().clear().apply();
            prompt();
        });
        menu.single("Back",true,this::prompt);
    }
    private void manual(){
        motion=new StrengthMotion();
        amount=set.optInt("goal");
        resumable=false;
        review();
    }
    private void begin(boolean resume){
        if(!resume)motion=new StrengthMotion();
        correction=resume?amount-motion.reps:0;
        resumable=false;
        var acc=sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if(acc==null||!sensors.registerListener(this,acc,20000)){
            menu.clear();menu.fixed();menu.alert("Motion unavailable");
            menu.pair("Manual",()->{if(!resume)amount=set.optInt("goal");review();},"Back",this::prompt);
            return;
        }
        var gyro=sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if(gyro!=null)sensors.registerListener(this,gyro,20000);
        menu.clear();menu.fixed();menu.body(set.optString("name")+" · "+set.optInt("goal"));
        count=menu.readout("","Reps");
        detail=menu.body("Hold still");
        menu.button("End set",true,this::end);
        began=SystemClock.elapsedRealtime();
        counting=true;getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        main.post(tick);
    }
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            if(!counting)return;
            long now=SystemClock.elapsedRealtime();
            if((now-began>=4500&&motion.resting(now))||now-began>=180000){
                resumable=true;
                end();return;
            }
            String reps=Integer.toString(motion.reps+correction);
            count.set(reps);
            String description=reps+" of "+set.optInt("goal")+" reps";
            if(!description.contentEquals(count.getContentDescription()))count.setContentDescription(description);
            detail.setText(!motion.ready()?"Hold still":motion.reps<2?"Counting…":
                String.format(Locale.US,"%.1f s / rep",motion.seconds()));
            main.postDelayed(this,200);
        }
    };
    @Override public void onSensorChanged(SensorEvent e){
        if(!counting)return;
        float[] v=e.values;
        if(e.sensor.getType()==Sensor.TYPE_ACCELEROMETER)motion.sample(e.timestamp/1000000,v[0],v[1],v[2]);
        else motion.rotate(v[0],v[1],v[2]);
    }
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy){}
    private void end(){
        sensors.unregisterListener(this);main.removeCallbacks(tick);
        counting=false;getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        amount=motion.reps+correction;review();
    }
    private void review(){
        remember=false;
        edit();
    }
    private boolean eligible(){return amount==motion.reps&&motion.features()!=null;}
    private void edit(){
        menu.clear();menu.fixed();
        String side=set.optString("each").trim();
        menu.line(set.optString("name")+(side.isEmpty()?"":" · L + R"),Look.INK,12);
        var easy=menu.key("Easy",false,()->save("easy"));
        var good=menu.key("Good",true,()->save("ok"));
        var hard=menu.key("Hard",false,()->save("hard"));
        java.util.function.IntConsumer update=value->{
            amount=value;
            for(var b:List.of(easy,good,hard)){
                b.setEnabled(value>0);
                b.setAlpha(value>0?1f:.55f);
            }
            if(!eligible())remember=false;
        };
        menu.stepper(amount,600,side.isEmpty()?"reps":"per side",update);
        menu.row(48,easy,good,hard);
        update.accept(amount);
        options(this::reviewOptions);
    }
    private void reviewOptions(){
        menu.clear();menu.fixed();
        String match=StrengthMotion.recognize(motion.features(),examples);
        if(match!=null)menu.body("Motion resembles "+match);
        if(resumable)menu.single("Resume",true,()->begin(true));
        if(eligible())menu.single(remember?"Forget choice":"Remember",false,()->{
            remember=!remember;
            edit();
        }).setContentDescription(remember?"Undo remember on watch":"Remember on watch");
        menu.pair("Back",this::edit,"Discard",this::load);
    }
    private void save(String effort){
        if(amount>0)exchange(set.optString("key")+" "+amount+" "+effort);
    }
    @Override protected void onPause(){if(counting)end();super.onPause();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
}
