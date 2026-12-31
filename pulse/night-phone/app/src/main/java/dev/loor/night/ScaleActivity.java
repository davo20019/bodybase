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
    private GuestControl guest;
    private TextView state,statusBadge,delivery,choose,pauseBtn,stopScanBtn,guide,retry,issue,review,alerts,outliers;
    private String message="";
    private boolean prompted;
    private final Runnable tick=new Runnable(){
        public void run(){render();main.postDelayed(this,1200);}
    };
    private TextView button(LinearLayout parent,String label,boolean primary,Runnable action){
        var b=u.button(label,primary);parent.addView(b,u.full(12));b.setOnClickListener(v->action.run());return b;
    }
    private void styleChoose(boolean primary){
        choose.setTextColor(primary?ON_ACCENT:ACCENT);
        choose.setTextSize(primary?18:BODY);
        choose.setMinHeight(u.dp(primary?52:48));
        if(primary)u.ripple(choose,ACCENT,16,ON_ACCENT);
        else u.rippleCard(choose,CARD,16,EDGE,Math.max(1,u.dp(3)/2),ACCENT);
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        var root=u.stack(false);u.insets(root);
        boolean lb=Latest.pounds(this);
        u.topBar(root,"Weight",u.info("saving",(lb?"Changes over 6.6 lb":"Changes over 3 kg")+" ask you first. Changes over "+(lb?"22 lb":"10 kg")
            +" wait under Review unusual readings.\n\nThe time shown is when this phone got the reading."),null);
        var scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        var body=u.stack(false);scroll.addView(body);u.pad(body,20,12);
        guest=new GuestControl(u,body);
        var card=u.group(body,16);u.pad(card,18,16);
        var head=u.stack(true);
        state=u.text("",NightUi.BODY+1,INK,true);
        head.addView(state,new LinearLayout.LayoutParams(0,-2,1));
        statusBadge=u.badge("",SOFT);
        var blp=u.size(-2,-2);blp.leftMargin=u.dp(8);
        head.addView(statusBadge,blp);
        card.addView(head,u.full(0));
        delivery=u.note(card,"",8);
        review=button(card,"Is this you?",true,this::confirm);
        outliers=button(card,"Review unusual readings",false,this::showOutliers);
        retry=button(card,(PhoneHost.LOCAL?"Try again":"Send to Mac now"),false,()->PressureSync.retry(this));
        guide=u.note(body,"",18);
        issue=u.note(body,"",9);issue.setTextColor(WARN);
        choose=button(body,"Find scale",true,this::setup);
        stopScanBtn=u.stopButton("Stop search",true);
        stopScanBtn.setOnClickListener(v->setup());
        body.addView(stopScanBtn,u.full(12));
        pauseBtn=u.stopButton("Pause automatic import",false);
        pauseBtn.setOnClickListener(v->setup());
        body.addView(pauseBtn,u.full(12));
        alerts=button(body,"Turn on notifications",false,()->startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())));
        u.heading(body,"Body composition",false);
        var compGroup=u.group(body,10);
        u.toggleRow(compGroup,R.drawable.ic_scale,"Include body composition data",
            "Off records weight only",
            ScaleService.prefs(this).getBoolean("signals",true),
            (box,on)->ScaleService.prefs(this).edit().putBoolean("signals",on).apply());
        u.note(body,"The scale may pass a small current through bare feet even when this is off. Read RENPHO’s safety instructions first.",10);
        setContentView(root);
        if(b==null&&getIntent().getBooleanExtra("review",false))confirm();
    }
    private boolean running(){return !ScaleService.state.isEmpty()&&ScaleService.prefs(this).getBoolean("enabled",false);}
    private void render(){
        guest.refresh();
        var p=ScaleService.prefs(this);
        boolean on=running(),searching=scanner!=null;
        var db=ScaleStore.get(this);
        var last=db.accepted();
        int pending=db.pending();
        boolean paired=PhoneHost.LOCAL||getSharedPreferences("mac",0).contains("token");
        var question=db.review();
        u.set(state,on?ScaleService.state:p.contains("address")?"Automatic import paused":"No scale connected");
        if(on)u.styleBadge(statusBadge,"On",ACCENT);
        else if(searching)u.styleBadge(statusBadge,"Searching",ACCENT);
        else u.styleBadge(statusBadge,"Off",SOFT);

        u.set(delivery,(last==null?"":Latest.mass(this,last.weight())+"  ·  "+Latest.when(this,last.at())+"\n")+
            (pending>0?pending+" waiting"+(paired?"":" · Connect your Mac on Today"):
                last==null?"No weigh-ins yet":(PhoneHost.LOCAL?"Saved on phone":"Saved on Mac")));
        retry.setVisibility(pending>0&&paired?View.VISIBLE:View.GONE);
        review.setVisibility(question==null?View.GONE:View.VISIBLE);
        outliers.setVisibility(db.hasOutliers()?View.VISIBLE:View.GONE);
        choose.setVisibility(!on&&!searching?View.VISIBLE:View.GONE);
        styleChoose(question==null);
        stopScanBtn.setVisibility(searching?View.VISIBLE:View.GONE);
        pauseBtn.setVisibility(on&&!searching?View.VISIBLE:View.GONE);
        u.set(guide,on?"Step on with your phone nearby.":
            searching?"Tap the scale with your foot to wake it.":"Works with the RENPHO ES-CS20M. Close other scale apps first.");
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
                    .setOnCancelListener(d->stopSearch()).create();
                chooser.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                chooser.show();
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
        u.choose("What does the scale display?",new String[]{"Kilograms (kg)","Pounds (lb)"},null,-1,k->{
            ScaleService.prefs(this).edit().putString("address",address).putInt("display",k+1)
                .putBoolean("enabled",true).remove("issue").apply();
            ScaleService.restore(this);render();
        });
    }
    private void confirm(){
        var item=ScaleStore.get(this).review();
        if(item!=null)confirm(item,false);
    }
    private void showOutliers(){
        var items=ScaleStore.get(this).outliers();
        if(items.isEmpty()){render();return;}
        var labels=new String[items.size()];
        var hints=new String[items.size()];
        for(int i=0;i<labels.length;i++){
            var item=items.get(i);
            labels[i]=Latest.mass(this,item.weight());
            hints[i]=MealPrompt.time(item.at());
        }
        u.choose("Unusual readings",labels,hints,-1,i->confirm(items.get(i),true));
    }
    private void confirm(QnScale.Reading item,boolean unusual){
        var dialog=new AlertDialog.Builder(this).setTitle(unusual?"Save this unusual reading?":"Is this you?")
            .setMessage(Latest.mass(this,item.weight())+"\n"+MealPrompt.time(item.at())+
                (unusual?"\n\nMore than "+(Latest.pounds(this)?"22 lb":"10 kg")+" from your last weight. “Not me” discards it.":""))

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
