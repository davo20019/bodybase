package dev.loor.night;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.graphics.SurfaceTexture;
import android.net.*;
import android.os.*;
import android.view.*;
import androidx.wear.remote.interactions.RemoteActivityHelper;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static dev.loor.night.NightUi.*;

/** A foreground check only. Every retry goes through framing and a fresh Start tap. */
public final class BreathActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final long LENGTH=143000;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ChestCamera camera=new ChestCamera();
    private BreathScreen ui;
    private boolean opened,visible,done,pending,useMic,dispatched,sent;
    private volatile String id;
    private long origin,epoch,lastGood,previewStart;
    private JSONArray chest;
    private BreathMic mic;
    private AlertDialog confirm;

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui=new BreathScreen(this);
        ui.preview.setSurfaceTextureListener(this);
        ui.back.setOnClickListener(v->back());
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        setup();
    }
    @android.annotation.SuppressLint("GestureBackNavigation") // Only used on API 31–32. Newer systems register the callback above.
    @Override public void onBackPressed(){back();}
    private void back(){
        if(id!=null)stopPrompt();
        else if(opened||pending)setup();
        else finish();
    }
    private void stopPrompt(){
        if(origin==0){setup();return;}
        if(confirm!=null&&confirm.isShowing())return;
        confirm=new AlertDialog.Builder(this).setTitle("Stop this check?")
            .setMessage("The unfinished recording will be discarded.")
            .setPositiveButton("Stop check",(d,w)->setup()).setNegativeButton("Keep recording",null).show();
    }
    private void setup(){
        release(true);
        ui.setup(v->choose(true),v->choose(false));
    }
    private boolean allowed(String name){return checkSelfPermission(name)==PERMISSION_GRANTED;}
    private void choose(boolean withMic){
        useMic=withMic;
        if(Listen.running||Listen.finishing){
            fail("Listening is active","Stop listening on the Sleep tab before starting a breathing check.");return;
        }
        ArrayList<String> need=new ArrayList<>();
        if(!allowed(Manifest.permission.CAMERA))need.add(Manifest.permission.CAMERA);
        if(useMic&&!allowed(Manifest.permission.RECORD_AUDIO))need.add(Manifest.permission.RECORD_AUDIO);
        if(!need.isEmpty()){requestPermissions(need.toArray(new String[0]),71);return;}
        frame();
    }
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] results){
        super.onRequestPermissionsResult(request,names,results);
        if(request!=71)return;
        if(!allowed(Manifest.permission.CAMERA))
            fail("Camera access needed","Allow camera access for BodyReadout in Android settings, then try again.");
        else if(useMic&&!allowed(Manifest.permission.RECORD_AUDIO))
            fail("Mic access needed","Allow microphone access in Android settings, or choose Change setup to continue without it.");
        else frame();
    }
    private void frame(){
        pending=true;
        ui.framing(useMic,v->start(),v->setup());
        ui.preview.setAlpha(0);ui.guide.setVisibility(View.INVISIBLE);
        ui.preview.post(this::open);
        main.postDelayed(cameraTimeout,6000);
    }
    private final Runnable cameraTimeout=()->{
        if(pending&&visible)fail("Camera didn’t open","Close any other camera apps and try again.");
    };
    private void open(){
        if(!pending||opened||done||!visible||!ui.preview.isAvailable()||ui.preview.getWidth()<1)return;
        pending=false;main.removeCallbacks(cameraTimeout);
        try{
            camera.open(ui.preview,(ms,v)->{
                if(v==null)return;
                lastGood=ms;
                if(origin!=0&&ms>=origin&&ms-origin<LENGTH)
                    chest.put(new JSONArray().put(ms-origin).put(v.intValue()));
            },()->fail("Camera stopped","Check camera access and close any other camera apps."));
            opened=true;previewStart=SystemClock.elapsedRealtime();
            ui.preview.setAlpha(1);ui.guide.setVisibility(View.VISIBLE);
            main.post(tick);
        }catch(Exception e){fail("Camera unavailable","Check camera access and close any other camera apps.");}
    }
    private void start(){
        if(!opened||id!=null)return;
        if(Listen.running||Listen.finishing){fail("Listening is active","Stop listening on the Sleep tab first.");return;}
        if(lastGood==0||SystemClock.elapsedRealtime()-lastGood>1000)return;
        String key=UUID.randomUUID().toString().replace("-","");
        id=key;ui.stage.setKeepScreenOn(true);ui.connecting(v->stopPrompt());
        WatchControl.worker.execute(()->{
            try{
                var cm=getSystemService(ConnectivityManager.class);
                var caps=cm.getNetworkCapabilities(cm.getActiveNetwork());
                if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)){
                    error(key,"Wi-Fi is off or unavailable",(PhoneHost.LOCAL?"Connect to private Wi-Fi and try again.":"Join the same home Wi-Fi as your Mac, then try again."));return;
                }
                // Only the accepted ticket is dispatched. Slow samples never start the watch or mic.
                for(int attempt=0;attempt<CheckClock.ATTEMPTS&&key.equals(id);attempt++){
                    try{
                        CheckClock clock=Push.checkTicket(this,key);
                        main.post(()->begin(key,clock));
                        return;
                    }catch(CheckClock.Slow slow){
                        main.post(()->{if(key.equals(id))ui.feedback.setText("Checking Wi-Fi timing again…");});
                    }
                }
                error(key,"Wi-Fi response was too slow","Move closer to your router and try again. The watch has not been started.");
            }catch(Exception e){
                if(PhoneHost.LOCAL)main.post(()->{
                    if(!key.equals(id))return;
                    fail("Watch not connected","");
                    ui.actions("Connect watch",v->PhoneHost.openWatch(this),"Try again",v->choose(useMic));
                });
                else error(key,"Couldn’t reach the paired Mac","Join your home Wi-Fi and wake the Mac.");
            }
        });
    }
    private void error(String key,String reason,String help){
        main.post(()->{if(key.equals(id))fail(reason,help);});
    }
    private void begin(String key,CheckClock clock){
        if(!key.equals(id)||!visible)return;
        origin=SystemClock.elapsedRealtime();
        try{epoch=clock.epochAt(origin);}
        catch(CheckClock.Slow slow){fail("Setup took too long","Try again with this screen open. The watch has not been started.");return;}
        chest=new JSONArray();
        if(useMic){
            if(!allowed(Manifest.permission.RECORD_AUDIO)){
                fail("Microphone permission needed","Allow microphone access or choose Change setup to use just the camera.");return;
            }
            mic=new BreathMic();
            try{mic.start(origin);}catch(RuntimeException e){
                fail("Mic couldn’t start","Check Android’s microphone switch or close other recording apps. You can also choose Change setup to use just the camera.");return;
            }
        }
        ui.capturing(useMic);
        ui.feedback.setText("Contacting your watch…");
        ui.time.setText("2:23");ui.progress.setProgress(0);
        dispatched=true;
        WatchControl.worker.execute(()->dispatch(key,clock.target));
    }
    private void dispatch(String key,String target){
        if(!key.equals(id))return;
        try{
            Intent intent=new Intent(Intent.ACTION_VIEW,Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE);
            new RemoteActivityHelper(getApplicationContext(),getMainExecutor()).startRemoteActivity(intent,null).get(10,TimeUnit.SECONDS);
            main.post(()->{if(key.equals(id))sent=true;});
        }catch(Exception|LinkageError e){
            error(key,"Couldn’t reach your watch","Check that Galaxy Wearable shows Connected and the watch is unlocked. If the watch started, wait for it to stop before retrying.");
        }
    }
    private final Runnable tick=new Runnable(){
        public void run(){
            if(!opened)return;
            long now=SystemClock.elapsedRealtime();
            boolean clear=lastGood>0&&now-lastGood<1000;
            if(origin!=0){
                long left=LENGTH-(now-origin);
                if(left<=0){complete();return;}
                long seconds=(left+999)/1000;
                ui.u.set(ui.time,String.format(Locale.US,"%d:%02d",seconds/60,seconds%60));
                ui.progress.setProgress((int)(1000*(LENGTH-left)/LENGTH));
                String hint=sent?(now-origin<12500?"Check for the watch countdown":"Recording on phone"):"Contacting your watch…";
                if(!clear)hint="Check the light and framing";
                else if(useMic&&mic!=null&&mic.failed())hint="Mic stopped · camera still running";
                ui.u.set(ui.feedback,hint);
            }else if(id==null){
                ui.ready(clear);
                ui.u.set(ui.feedback,clear?"Camera ready":now-previewStart<1800?"Checking camera…":"Add light or try a patterned shirt");
            }
            main.postDelayed(this,250);
        }
    };
    private void complete(){
        String key=id;
        JSONArray frames=chest;
        Object levels=mic==null?JSONObject.NULL:mic.close();mic=null;
        done=true;release(false);
        ui.page(4,"Finished","Check complete","Camera and microphone are off.");
        ui.info(R.drawable.ic_laptop,ACCENT,"Saving…","");
        if(PhoneHost.LOCAL)ui.actions("Done",v->finish(),"View results",v->{if(PhoneHost.openDashboard(this,"archive"))finish();});
        else{ui.caption("See the results in Recordings on your Mac.");ui.actions("Done",v->finish(),"",null);}
        int audioCount=levels instanceof JSONArray?((JSONArray)levels).length():-1;
        ui.feedback.setText(frames.length()==0?"No usable camera frames":audioCount==0?"No usable mic levels":"");
        WatchControl.worker.execute(()->{
            try{
                JSONObject doc=new JSONObject().put("kind","breathing-v1").put("id",key)
                    .put("base",epoch).put("camera",frames).put("mic",levels);
                BreathSync.queue(this,key,doc);
                main.post(()->delivery(key));
            }catch(Exception e){main.post(()->ui.info(R.drawable.ic_info,WARN,"Not saved","Free up space on the phone, then try again."));}
        });
    }
    private void delivery(String key){
        if(isDestroyed()||isFinishing())return;
        if(BreathSync.file(this,key).exists()){
            ui.info(PhoneHost.LOCAL?R.drawable.ic_phone:R.drawable.ic_laptop,ACCENT,(PhoneHost.LOCAL?"Saving…":"Waiting for your Mac"),(PhoneHost.LOCAL?"":"Syncs on home Wi-Fi. You can close this screen."));
            main.postDelayed(()->delivery(key),1500);
        }else ui.info(R.drawable.ic_checked,ACCENT,(PhoneHost.LOCAL?"Saved on this phone":"Saved on your Mac"),"The watch recording can take a few minutes.");
    }
    private void fail(String reason,String next){
        if(done)return;
        release(true);
        ui.failed(reason,next,v->choose(useMic),v->setup());
    }
    private void release(boolean cancel){
        String key=id;id=null;
        if(confirm!=null){confirm.dismiss();confirm=null;}
        if(cancel&&dispatched&&key!=null)WatchControl.request(this,"stop",key);
        sent=dispatched=false;
        if(mic!=null){mic.close();mic=null;}
        origin=0;opened=pending=false;chest=null;lastGood=0;
        main.removeCallbacks(tick);main.removeCallbacks(cameraTimeout);
        ui.stage.setKeepScreenOn(false);camera.close();
    }
    @Override protected void onResume(){super.onResume();visible=true;if(pending)ui.preview.post(this::open);}
    @Override protected void onPause(){
        visible=false;
        if(opened||pending||id!=null)fail("Check interrupted","Keep BodyReadout open and the phone unlocked until the timer ends.");
        super.onPause();
    }
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
    public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h){ui.preview.post(this::open);}
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s){if(opened)fail("Camera stopped","Keep this screen open during the check.");return true;}
    public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){if(pending)ui.preview.post(this::open);}
    public void onSurfaceTextureUpdated(SurfaceTexture s){}
}
