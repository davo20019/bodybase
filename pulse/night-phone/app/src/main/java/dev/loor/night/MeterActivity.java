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
    private TextView state,statusBadge,guide,delivery,choose,pauseBtn,bluetooth,retry,issue,missing,alerts;
    private String message="";
    private boolean prompted;
    private final Runnable tick=new Runnable(){
        public void run(){render();main.postDelayed(this,1200);}
    };
    private TextView button(LinearLayout parent,String label,boolean primary,Runnable action){
        var b=u.button(label,primary);parent.addView(b,u.full(12));b.setOnClickListener(v->action.run());return b;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        var root=u.stack(false);u.insets(root);
        u.topBar(root,"Blood sugar meter",null,null);
        var scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        var body=u.stack(false);scroll.addView(body);u.pad(body,20,12);
        var card=u.group(body,16);u.pad(card,18,16);
        var head=u.stack(true);
        state=u.text("",NightUi.BODY+1,INK,true);
        head.addView(state,new LinearLayout.LayoutParams(0,-2,1));
        statusBadge=u.badge("",SOFT);
        var blp=u.size(-2,-2);blp.leftMargin=u.dp(8);
        head.addView(statusBadge,blp);
        card.addView(head,u.full(0));
        delivery=u.note(card,"",8);
        retry=button(card,(PhoneHost.LOCAL?"Retry local import":"Send to Mac now"),false,()->PressureSync.retry(this));
        missing=button(body,"Before or after food?",false,this::inbox);
        guide=u.note(body,"",18);
        issue=u.note(body,"",9);issue.setTextColor(WARN);
        bluetooth=button(body,"Bluetooth settings",false,()->startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        choose=button(body,"Choose my meter",true,this::setup);
        pauseBtn=u.stopButton("Pause automatic import",false);
        pauseBtn.setOnClickListener(v->setup());
        body.addView(pauseBtn,u.full(12));
        alerts=button(body,"Turn on reminders",false,()->startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())));
        u.note(body,"Check that the meter shows the right time.",18);
        setContentView(root);
        if(b==null&&getIntent().getBooleanExtra("inbox",false))inbox();
    }
    private boolean enabled(){return MeterService.prefs(this).getBoolean("enabled",false);}
    private void render(){
        var p=MeterService.prefs(this);
        var db=MeterStore.get(this);
        int pending=db.pending(),open=db.missing();
        boolean on=enabled(),active=on&&!MeterService.state.isEmpty(),paired=PhoneHost.LOCAL||getSharedPreferences("mac",0).contains("token");
        String status=!on?p.contains("address")?"Paused":"Set up your meter":
            !MeterService.allowed(this)?"Nearby devices required":MeterService.state.isEmpty()?"Paused":MeterService.state;
        u.set(state,status);
        if(!on&&!p.contains("address"))u.styleBadge(statusBadge,"Off",SOFT);
        else if(on&&!MeterService.allowed(this))u.styleBadge(statusBadge,"Fix",WARN);
        else if(!on||MeterService.state.isEmpty())u.styleBadge(statusBadge,"Off",SOFT);
        else u.styleBadge(statusBadge,"On",ACCENT);

        String sync=pending>0?pending+(PhoneHost.LOCAL?" pending local import":" waiting for your Mac · Saved on phone"):db.delivered()?(PhoneHost.LOCAL?"Readings saved on phone":"Readings saved on Mac"):"No readings yet";
        if(!paired)sync+="\nConnect your Mac on the Today screen to send readings.";
        if(p.contains("checked"))sync+="\nLast check · "+MealPrompt.time(p.getLong("checked",0));
        u.set(delivery,sync);
        retry.setVisibility(pending>0&&paired?View.VISIBLE:View.GONE);
        missing.setVisibility(open==0?View.GONE:View.VISIBLE);u.set(missing,"Before or after food? ("+open+")");
        choose.setVisibility(active?View.GONE:View.VISIBLE);
        pauseBtn.setVisibility(active?View.VISIBLE:View.GONE);
        u.set(guide,on?"":"1. Pair the meter in Bluetooth settings with its PIN.\n2. Come back and tap Choose my meter.");
        guide.setVisibility(on?View.GONE:View.VISIBLE);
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
        List<String> labels=new ArrayList<>();
        List<String> hints=new ArrayList<>();
        for(var device:adapter.getBondedDevices()){
            String address=device.getAddress();
            String name=device.getAlias();
            if(name==null)name=device.getName();
            devices.add(device);
            labels.add(name==null?"Bluetooth device":name);
            hints.add(address.substring(12));
        }
        if(labels.isEmpty()){message="No paired devices yet. Pair the meter in Bluetooth settings.";render();return;}
        u.choose("Choose your meter",labels.toArray(new String[0]),hints.toArray(new String[0]),-1,index->{
            String address=devices.get(index).getAddress();
            MeterService.prefs(this).edit().putString("address",address).putBoolean("enabled",true).remove("issue").apply();
            MeterService.restore(this);render();
        });
    }
    private void inbox(){
        var rows=MeterStore.get(this).rows(true,-1);
        if(rows.isEmpty())return;
        if(rows.size()==1){mark(rows.get(0));return;}
        String[] labels=rows.stream().map(r->r.value()+" mg/dL").toArray(String[]::new);
        String[] hints=rows.stream().map(r->MealPrompt.time(r.at())).toArray(String[]::new);
        u.choose("Choose a test",labels,hints,-1,k->mark(rows.get(k)));
    }
    private void mark(MeterStore.Item item){
        String[] labels=Arrays.stream(Glucose.Timing.values()).map(t->t.label).toArray(String[]::new);
        u.choose(item.value()+" mg/dL",labels,null,-1,k->MeterStore.worker.execute(()->{
            MealPrompt.answer(getApplicationContext(),item.id(),Glucose.Timing.values()[k]);
            main.post(this::render);
        }),MealPrompt.time(item.at()));
    }
    @Override protected void onResume(){super.onResume();main.post(tick);PressureSync.retry(this);}
    @Override protected void onPause(){main.removeCallbacks(tick);super.onPause();}
}
