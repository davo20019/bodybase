package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;
import static dev.loor.night.NightUi.*;

@SuppressLint("MissingPermission")
public final class ScaleActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private NightUi u;
    private TextView state,delivery,choose,guide,retry,issue,review,alerts;
    private CheckBox signals;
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
        u.heading(body,"Weight",true);
        var card=u.group(body,18);u.pad(card,18,18);
        state=u.text("",18,MINT,true);card.addView(state,u.full(0));
        delivery=u.note(card,"",8);
        review=button(card,"Is this you?",true,this::confirm);
        retry=button(card,"Retry Mac sync",false,()->PressureSync.retry(this));
        guide=u.note(body,"",19);
        issue=u.note(body,"",9);issue.setTextColor(SUN);
        choose=button(body,"Find scale",true,this::setup);
        alerts=button(body,"Enable notifications",false,()->startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())));
        u.heading(body,"Body composition",false);
        signals=new CheckBox(this);
        signals.setText("Send raw scale data to Mac");
        signals.setTextColor(INK);signals.setTextSize(16);signals.setMinHeight(u.dp(48));
        signals.setChecked(ScaleService.prefs(this).getBoolean("signals",true));
        signals.setOnCheckedChangeListener((box,on)->ScaleService.prefs(this).edit().putBoolean("signals",on).apply());
        body.addView(signals,u.full(5));
        u.note(body,"Includes resistance when available, battery and firmware if reported. Your Mac calculates estimates under Body composition. Turn off for weight-only uploads on future weigh-ins.",6);
        u.note(body,"This setting controls data sharing only. The scale may still pass a small current through bare feet. Check RENPHO’s safety instructions before use.",9);
        u.heading(body,"Sharing a scale",false);
        u.note(body,"Confirm your first weigh-in and any change over 3 kg. Smaller changes, including exactly 3 kg, save automatically. Someone close to your weight could be included.",10);
        u.note(body,"Only accepted weigh-ins go to your paired Mac. The Pixel uses the time the scale finishes measuring.",12);
        setContentView(scroll);
        if(b==null&&getIntent().getBooleanExtra("review",false))confirm();
    }
    private boolean running(){return !ScaleService.state.isEmpty()&&ScaleService.prefs(this).getBoolean("enabled",false);}
    private void render(){
        var p=ScaleService.prefs(this);
        boolean on=running();
        var db=ScaleStore.get(this);
        var last=db.accepted();
        int pending=db.pending();
        boolean paired=getSharedPreferences("mac",0).contains("token");
        var question=db.review();
        u.set(state,on?ScaleService.state:p.contains("address")?"Automatic import paused":"RENPHO ES-CS20M");
        u.set(delivery,(last==null?"":"Last confirmed  ·  "+last.kg()+" kg  ·  "+MealPrompt.time(last.at())+"\n"+last.signal()+"\n")+
            (pending>0?pending+" waiting on phone  ·  "+(paired?"Will retry":"Pair Mac"):
                last==null?"No confirmed weigh-ins yet":"Saved on Mac"));
        retry.setVisibility(pending>0&&paired?View.VISIBLE:View.GONE);
        review.setVisibility(question==null?View.GONE:View.VISIBLE);
        u.set(choose,on?"Pause automatic import":scanner!=null?"Stop search":"Find scale");
        u.set(guide,on?"RENPHO ES-CS20M  ·  "+p.getString("address","")+"\nKeep Bluetooth on. Step on the scale with your Pixel nearby, even with the screen off.":
            scanner!=null?"Tap the scale with your foot to wake it. Choose your scale below.":
            "Tap Find scale, then wake your ES-CS20M with a quick tap of your foot. Close other scale apps during setup.");
        var nm=getSystemService(NotificationManager.class);
        var channel=nm.getNotificationChannel("scale_review");
        alerts.setVisibility(!nm.areNotificationsEnabled()||(channel!=null&&channel.getImportance()==0)?View.VISIBLE:View.GONE);
        String info=message.isEmpty()?p.getString("issue",""):message;
        issue.setVisibility(info.isEmpty()?View.GONE:View.VISIBLE);u.set(issue,info);
    }
    private void setup(){
        message="";
        if(scanner!=null){stopSearch();render();return;}
        if(running()){
            ScaleService.prefs(this).edit().putBoolean("enabled",false).remove("issue").apply();
            stopService(new Intent(this,ScaleService.class));render();return;
        }
        if(Listen.running){message="Stop night listening before changing device permissions.";render();return;}
        var asks=new ArrayList<String>();
        if(!MeterService.allowed(this)){asks.add(Manifest.permission.BLUETOOTH_CONNECT);asks.add(Manifest.permission.BLUETOOTH_SCAN);}
        if(Build.VERSION.SDK_INT>=33&&!getSystemService(NotificationManager.class).areNotificationsEnabled()&&!prompted)
            asks.add(Manifest.permission.POST_NOTIFICATIONS);
        if(!asks.isEmpty()){prompted=true;requestPermissions(asks.toArray(new String[0]),74);return;}
        find();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==74)find();
    }
    private BluetoothLeScanner scanner;
    private AlertDialog chooser;
    private final ArrayList<String> addresses=new ArrayList<>();
    private ArrayAdapter<String> names;
    private final Runnable timeout=()->{message="Search ended. Wake the scale and try again.";stopSearch();render();};
    private void stopSearch(){
        main.removeCallbacks(timeout);
        if(scanner!=null)try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
        scanner=null;
        if(chooser!=null){chooser.dismiss();chooser=null;}
    }
    private final ScanCallback scan=new ScanCallback(){
        @Override public void onScanFailed(int error){message="Bluetooth scan failed. Try again in a minute.";stopSearch();render();}
        @Override public void onScanResult(int type,ScanResult r){
            if(scanner==null||!r.isConnectable()||r.getScanRecord()==null)return;
            var record=r.getScanRecord();
            String address=r.getDevice().getAddress(),label=record.getDeviceName();
            if(addresses.contains(address)||!QnScale.candidate(label,address,record.getManufacturerSpecificData(65535)))return;
            addresses.add(address);
            names.add((label==null?"QN scale":label)+"\n"+address);
            if(chooser==null){
                chooser=new AlertDialog.Builder(ScaleActivity.this).setTitle("Choose your RENPHO")
                    .setAdapter(names,(d,k)->unit(addresses.get(k))).setNegativeButton("Cancel",(d,k)->stopSearch())
                    .setOnCancelListener(d->stopSearch()).show();
            }
        }
    };
    private void find(){
        var adapter=getSystemService(BluetoothManager.class).getAdapter();
        if(!MeterService.allowed(this)){message="Allow Nearby devices in app permissions.";render();return;}
        if(adapter==null||!adapter.isEnabled()){message="Turn on Bluetooth first.";render();return;}
        addresses.clear();
        names=new ArrayAdapter<>(this,android.R.layout.simple_list_item_1);
        try{
            scanner=adapter.getBluetoothLeScanner();
            scanner.startScan(null,new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan);
            main.postDelayed(timeout,45000);render();
        }catch(RuntimeException e){scan.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);}
    }
    private void unit(String address){
        stopSearch();
        new AlertDialog.Builder(this).setTitle("What does the scale display?")
            .setItems(new String[]{"Kilograms (kg)","Pounds (lb)"},(d,k)->{
                ScaleService.prefs(this).edit().putString("address",address).putInt("display",k+1)
                    .putBoolean("enabled",true).remove("issue").apply();
                ScaleService.restore(this);render();
            }).setNegativeButton("Cancel",null).show();
    }
    private void confirm(){
        var item=ScaleStore.get(this).review();
        if(item==null)return;
        var dialog=new AlertDialog.Builder(this).setTitle("Is this you?")
            .setMessage(item.kg()+" kg\n"+MealPrompt.time(item.at())+"\n"+item.signal()+"\n\nOnly confirmed weigh-ins go to your Mac.")
            .setPositiveButton("Yes, save",(d,k)->answer(item,true))
            .setNegativeButton("Not me",(d,k)->answer(item,false))
            .setNeutralButton("Later",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
    }
    private void answer(QnScale.Reading item,boolean yes){
        ScaleStore.get(this).answer(item,yes);
        ScaleService.prompt(this);render();
        if(yes)PressureSync.retry(this);
    }
    @Override protected void onResume(){super.onResume();main.post(tick);PressureSync.retry(this);}
    @Override protected void onPause(){main.removeCallbacks(tick);stopSearch();super.onPause();}
}
