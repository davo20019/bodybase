package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;
import static dev.loor.night.NightUi.*;

@SuppressLint("MissingPermission")
public final class MeterActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private NightUi u;
    private TextView state,guide,delivery,choose,bluetooth,retry,issue,missing,alerts;
    private String message="";
    private boolean prompted;
    private final Runnable tick=new Runnable(){
        public void run(){render();main.postDelayed(this,1200);}
    };
    private TextView button(LinearLayout parent,String label,boolean primary,Runnable action){
        var b=u.button(label,0,primary);parent.addView(b,u.full(12));b.setOnClickListener(v->action.run());return b;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        var scroll=new ScrollView(this);u.insets(scroll);
        var body=u.stack(false);scroll.addView(body);u.pad(body,20,10);
        var back=u.text("‹   Health data",16,MINT,true);
        back.setMinHeight(u.dp(48));back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v->finish());body.addView(back,u.full(0));
        u.heading(body,"Accu-Chek Guide",true);
        var card=u.group(body,18);u.pad(card,18,18);
        state=u.text("",18,MINT,true);card.addView(state,u.full(0));
        delivery=u.note(card,"",8);
        retry=button(card,"Retry Mac sync",false,()->PressureSync.retry(this));
        missing=button(body,"Add timing",false,this::inbox);
        guide=u.note(body,"",19);
        issue=u.note(body,"",9);issue.setTextColor(SUN);
        choose=button(body,"Choose paired meter",true,this::setup);
        bluetooth=button(body,"Bluetooth settings",false,()->startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        alerts=button(body,"Enable timing notifications",false,()->startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())));
        u.heading(body,"How it works",false);
        u.note(body,"The first sync imports saved tests. After that, Pulse Night asks for new tests when your meter connects. Keep Bluetooth on and the Pixel nearby.",9);
        u.note(body,"Check that the meter and phone show the same local time. Pulse Night never changes the meter clock or deletes tests.",12);
        u.note(body,"Unmarked tests sync immediately. Add timing here or from the notification whenever you like.",12);
        setContentView(scroll);
        if(b==null&&getIntent().getBooleanExtra("inbox",false))inbox();
    }
    private boolean enabled(){return MeterService.prefs(this).getBoolean("enabled",false);}
    private void render(){
        var p=MeterService.prefs(this);
        var db=MeterStore.get(this);
        int pending=db.pending(),open=db.missing();
        boolean on=enabled(),paired=getSharedPreferences("mac",0).contains("token");
        String status=!on?p.contains("address")?"Listening paused":"Set up your meter":
            !MeterService.allowed(this)?"Nearby devices required":MeterService.state.isEmpty()?"Listener paused":MeterService.state;
        u.set(state,status);
        String sync=pending>0?pending+" waiting for Mac · Saved on phone":db.delivered()?"Previous imports · Saved on Mac":"No meter readings received yet";
        if(!paired)sync+="\nPair your Mac from Tonight to sync.";
        if(p.contains("checked"))sync+="\nLast check · "+MealPrompt.time(p.getLong("checked",0));
        if(p.getInt("skipped",0)>0)sync+="\nSkipped "+p.getInt("skipped",0)+" control or invalid tests";
        u.set(delivery,sync);
        retry.setVisibility(pending>0&&paired?View.VISIBLE:View.GONE);
        missing.setVisibility(open==0?View.GONE:View.VISIBLE);u.set(missing,"Add timing  ·  "+open+" unmarked");
        u.set(choose,on&&!MeterService.state.isEmpty()?"Pause automatic import":"Choose paired meter");
        u.set(guide,on?"Automatic import uses only the selected meter. You can close Pulse Night.":
            "Pair once in Android Bluetooth settings using the PIN on the meter. Then choose your Accu-Chek Guide below.");
        bluetooth.setVisibility(on?View.GONE:View.VISIBLE);
        NotificationManager nm=getSystemService(NotificationManager.class);
        var channel=nm.getNotificationChannel("guide_meal");
        alerts.setVisibility(!nm.areNotificationsEnabled()||(channel!=null&&channel.getImportance()==0)?View.VISIBLE:View.GONE);
        String info=message.isEmpty()?p.getString("issue",""):message;
        issue.setVisibility(info.isEmpty()?View.GONE:View.VISIBLE);u.set(issue,info);
    }
    private void setup(){
        message="";
        if(enabled()&&!MeterService.state.isEmpty()){
            MeterService.prefs(this).edit().putBoolean("enabled",false).remove("issue").apply();
            stopService(new Intent(this,MeterService.class));render();return;
        }
        if(Listen.running){message="Stop night listening before changing device permissions.";render();return;}
        var asks=new ArrayList<String>();
        if(!MeterService.allowed(this)){asks.add(Manifest.permission.BLUETOOTH_CONNECT);asks.add(Manifest.permission.BLUETOOTH_SCAN);}
        if(Build.VERSION.SDK_INT>=33&&!getSystemService(NotificationManager.class).areNotificationsEnabled()&&!prompted)
            asks.add(Manifest.permission.POST_NOTIFICATIONS);
        if(!asks.isEmpty()){prompted=true;requestPermissions(asks.toArray(new String[0]),72);return;}
        select();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==72)select();
    }
    private void select(){
        var adapter=getSystemService(BluetoothManager.class).getAdapter();
        if(!MeterService.allowed(this)){message="Allow Nearby devices in app permissions.";render();return;}
        if(adapter==null||!adapter.isEnabled()){message="Turn on Bluetooth first.";render();return;}
        List<BluetoothDevice> devices=new ArrayList<>();
        List<String> names=new ArrayList<>();
        for(var device:adapter.getBondedDevices()){
            String address=device.getAddress();
            String name=device.getAlias();
            if(name==null)name=device.getName();
            devices.add(device);names.add((name==null?"Bluetooth device":name)+"  ·  "+address.substring(12));
        }
        if(names.isEmpty()){message="No paired devices yet. Pair the meter in Bluetooth settings.";render();return;}
        new AlertDialog.Builder(this).setTitle("Select your Accu-Chek Guide")
            .setItems(names.toArray(new String[0]),(dialog,index)->{
                String address=devices.get(index).getAddress();
                MeterService.prefs(this).edit().putString("address",address).putBoolean("enabled",true).remove("issue").apply();
                MeterService.restore(this);render();
            }).setNegativeButton("Cancel",null).show();
    }
    private void inbox(){
        var rows=MeterStore.get(this).rows(true,-1);
        if(rows.isEmpty())return;
        if(rows.size()==1){mark(rows.get(0));return;}
        String[] dates=rows.stream().map(r->MealPrompt.time(r.at())+"  ·  "+r.value()+" mg/dL").toArray(String[]::new);
        secure(new AlertDialog.Builder(this).setTitle("Choose a test")
            .setItems(dates,(d,k)->mark(rows.get(k))).setNegativeButton("Later",null));
    }
    private void mark(MeterStore.Item item){
        String[] labels=Arrays.stream(Glucose.Timing.values()).limit(4).map(t->t.label).toArray(String[]::new);
        secure(new AlertDialog.Builder(this).setTitle(item.value()+" mg/dL\n"+MealPrompt.time(item.at()))
            .setItems(labels,(d,k)->MeterStore.worker.execute(()->{
                MealPrompt.answer(getApplicationContext(),item.id(),Glucose.Timing.values()[k]);
                main.post(this::render);
            })).setNegativeButton("Later",null));
    }
    private void secure(AlertDialog.Builder builder){
        var dialog=builder.create();dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
    }
    @Override protected void onResume(){super.onResume();main.post(tick);PressureSync.retry(this);}
    @Override protected void onPause(){main.removeCallbacks(tick);super.onPause();}
}
