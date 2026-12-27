package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;
import static dev.loor.night.NightUi.*;

/** Home commands go to the paired tracker. Gym discovery and recording need only this phone. */
@SuppressLint("MissingPermission")
public final class DevicesActivity extends Activity {
    private NightUi u;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView status;
    private BluetoothLeScanner scanner;
    private BluetoothGatt probe;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Set<String> found=new HashSet<>();
    private int generation;
    private boolean recording,visible;
    private final Runnable timeout=()->{disconnect();status.setText("Could not check this machine. Wake it and scan again.");};
    private final Runnable stop=this::stopScan;
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);scroll=new ScrollView(this);u.insets(scroll);
        body=u.stack(false);scroll.addView(body);u.pad(body,20,16);setContentView(scroll);
    }
    @Override protected void onResume(){
        super.onResume();visible=true;
        if(GymService.active)recording=true;
        if(recording)live();
        else if(getIntent().getBooleanExtra("gym",false))gym();
        else home();
    }
    @Override protected void onPause(){
        visible=false;generation++;stopScan();disconnect();main.removeCallbacks(tick);super.onPause();
    }
    private void page(String title,String text){
        generation++;stopScan();disconnect();main.removeCallbacks(tick);
        body.removeAllViews();scroll.scrollTo(0,0);u.back(body);u.heading(body,title,true);
        status=u.note(body,text,10);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }
    private TextView button(String name,boolean primary,Runnable action){
        var b=u.button(name,primary);body.addView(b,u.full(14));b.setOnClickListener(v->action.run());return b;
    }
    private void queue(){
        int count=GymStore.pending(this).length;
        if(count>0){
            u.note(body,count+(count==1?" workout":" workouts")+" saved on this phone. "+
                (HomeDevices.paired(this)?"Will sync when your Mac is reachable on Wi-Fi.":"Pair your Mac on Today to sync."),14);
            if(HomeDevices.paired(this))button("Sync now",false,()->{PressureSync.retry(this);int g=generation;main.postDelayed(()->{if(visible&&generation==g)home();},1500);});
        }else if("Workout saved".equals(GymService.message))u.note(body,"Workout synced to your Mac.",14);
    }
    private void home(){
        recording=false;
        page("Your devices","Choose where you’ll use your equipment.");
        button("Start a gym workout",true,this::gym);
        button("Add home equipment",false,()->remoteScan(false));
        queue();
        u.heading(body,"Home equipment",false);
        var msg=u.note(body,HomeDevices.paired(this)?"Checking your Mac…":"Connect your Mac on Today to set up home equipment.",8);
        var list=u.group(body,12);
        u.heading(body,"Health devices",false);
        var accessories=u.group(body,12);
        for(int i=0;i<HomeDevices.ACCESSORIES.length;i++){
            int index=i;
            u.row(accessories,new int[]{R.drawable.ic_health,R.drawable.ic_glucose,R.drawable.ic_scale,R.drawable.ic_breath}[i],
                ACCENT,HomeDevices.NAMES[i],"",v->{
                    if(index==0&&(!HomeDevices.paired(this)||Listen.running)){
                        status.setText("Connect your Mac and stop listening before setting up your cuff.");return;
                    }
                    startActivity(new Intent(this,HomeDevices.SCREENS[index]));
                });
        }
        if(!HomeDevices.paired(this))return;
        int g=generation;
        new Thread(()->{
            try{
                var state=HomeDevices.request(this,"phone",HomeDevices.inventory(this,null));
                main.post(()->{
                    if(!visible||generation!=g)return;
                    var rows=state.optJSONArray("devices");
                    if(rows==null){msg.setText("Start BodyReadout on your Mac. Gym workouts work offline.");return;}
                    msg.setText(rows.length()==0?"No home equipment yet.":"Your Mac records these automatically. Tap a device to manage it.");
                    for(int i=0;i<rows.length();i++){
                        var d=rows.optJSONObject(i);
                        if(d==null)continue;
                        String type=FitnessData.NAMES.getOrDefault(d.optString("kind"),"Equipment");
                        u.row(list,R.drawable.ic_laptop,ACCENT,d.optString("name"),type+" · "+d.optString("status"),v->manage(d));
                    }
                    int i=Arrays.asList(HomeDevices.ACCESSORIES).indexOf(state.optString("setup"));
                    if(i>=0&&!Listen.running){
                        button("Continue setup · "+HomeDevices.NAMES[i],true,()->{
                            HomeDevices.ack(getApplicationContext(),i);
                            startActivity(new Intent(this,HomeDevices.SCREENS[i]));
                        });
                    }
                });
            }catch(Exception e){main.post(()->{if(g==generation)msg.setText("Mac offline. You can still record a gym workout.");});}
        }).start();
        button("Refresh devices",false,this::home);
    }
    private interface Result{void show(JSONObject response)throws JSONException;}
    private void remote(String action,JSONObject args,String progress,Result done){
        page("Home equipment",progress);
        int g=generation;
        new Thread(()->{
            JSONObject reply=null;
            try{reply=HomeDevices.request(this,action,args);}catch(Exception ignored){}
            JSONObject r=reply;
            main.post(()->{
                if(!visible||g!=generation)return;
                if(r!=null&&r.isNull("error")){
                    try{done.show(r);return;}catch(JSONException ignored){}
                }
                status.setText(r!=null?r.optString("error","Refresh your devices and retry."):
                    "Check home Wi-Fi and open BodyReadout on your paired Mac.");
                button("Back to devices",false,this::home);
            });
        }).start();
    }
    private void remoteScan(boolean expanded){
        if(!HomeDevices.paired(this)){status.setText("First connect your Mac on Today.");return;}
        var args=new JSONObject();
        try{args.put("expanded",expanded);}catch(JSONException ignored){}
        remote("scan",args,"Scanning near your Mac for 8 seconds…",r->{
            var rows=r.getJSONArray("nearby");
            page("Nearby at home",rows.length()==0?"No equipment found. Wake your machine and try again.":"Tap a device to check compatibility.");
            var list=u.group(body,14);
            for(int i=0;i<rows.length();i++){
                var d=rows.getJSONObject(i);
                boolean known=d.optBoolean("known");
                u.row(list,R.drawable.ic_link,ACCENT,d.optString("name"),d.optString("category")+" · "+d.optString("suffix")+
                    (known?" · Already saved":""),known?null:v->inspect(d));
            }
            button("Scan again",false,()->remoteScan(expanded));
            if(!expanded)button("Show other Bluetooth devices",false,()->remoteScan(true));
            button("Back to devices",false,this::home);
        });
    }
    private void inspect(JSONObject d){
        String id=d.optString("id");
        remote("inspect",HomeDevices.args("id",id),"Checking supported data…",r->{
            var types=r.getJSONArray("kinds");
            page("Connect at home","Choose how to use this device. Your Mac will reconnect automatically.");
            var name=input(d.optString("name"));
            for(int i=0;i<types.length();i++){
                String kind=types.getString(i);
                button("Connect · "+FitnessData.NAMES.get(kind),true,()->remote("connect",
                    HomeDevices.args("id",id,"kind",kind,"name",name.getText().toString()),"Saving…",v->home()));
            }
            button("Cancel",false,this::home);
        });
    }
    private EditText input(String value){
        var v=new EditText(this);v.setSingleLine();v.setText(value);v.setHint("Device name");v.setTextColor(INK);
        v.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        body.addView(v,u.full(16));return v;
    }
    private void manage(JSONObject d){
        String id=d.optString("id"),title=d.optString("name");
        page("Manage device",title+" · "+d.optString("status"));
        if(!d.optBoolean("enabled")){
            button("Enable",true,()->remote("enable",HomeDevices.args("id",id),"Enabling…",r->home()));
        }else{
            var name=input(title);
            button("Save name",true,()->remote("rename",HomeDevices.args("id",id,"name",name.getText().toString()),"Saving…",r->home()));
            String action=d.optBoolean("configured")?"Disable":"Forget";
            if(!d.optBoolean("active"))button(action,false,()->new AlertDialog.Builder(this).setTitle(action+" "+title+"?")
                .setMessage("Your workout history will stay on your Mac.").setNegativeButton("Cancel",null)
                .setPositiveButton(action,(x,k)->remote("forget",HomeDevices.args("id",id),"Updating…",r->home())).show());
        }
        button("Back to devices",false,this::home);
    }
    private void gym(){
        recording=false;
        page("Gym workout","Record on this phone. Only tap Start when the machine is yours to use.");
        if(!GymService.message.isEmpty())u.note(body,GymService.message,12);
        queue();
        var saved=GymStore.saved(this);
        if(!saved.isEmpty()){
            u.heading(body,"Remembered equipment",false);
            var group=u.group(body,12);
            for(var d:saved){
                String until=d.mode()==FitnessData.ALWAYS?"Always":("Until "+Latest.when(this,d.last()+FitnessData.WINDOW));
                u.row(group,R.drawable.ic_link,ACCENT,d.name(),FitnessData.NAMES.get(d.kind())+" · "+until,v->ready(d,true));
            }
        }
        button("Connect new device",true,()->scan(false));
        button("Back to devices",false,this::home);
    }
    private void ready(GymStore.Machine d,boolean known){
        page(d.name(),FitnessData.NAMES.get(d.kind())+" · "+suffix(d.address())+"\nRecording starts when you move after tapping Start.");
        u.heading(body,"Remember this machine",false);
        String[] names={"Just this workout","48 hours after each workout","Always on this phone"};
        int[] mode={d.mode()};
        var pick=button(names[mode[0]],false,()->{});
        pick.setOnClickListener(v->u.choose("Remember this machine",names,null,mode[0],n->{mode[0]=n;pick.setText(names[n]);}));
        button("Start workout",true,()->{
            if(!permissions())return;
            if(GymService.active){live();return;}
            if(known&&!FitnessData.remembered(d.mode(),d.last(),System.currentTimeMillis())){
                gym();status.setText("This saved machine expired. Scan again.");return;
            }
            try{
                startForegroundService(new Intent(this,GymService.class).putExtra("address",d.address())
                    .putExtra("kind",d.kind()).putExtra("name",d.name()).putExtra("mode",mode[0]));
                recording=true;live();
            }catch(RuntimeException e){status.setText("Check Nearby devices access and try again.");}
        });
        if(known)button("Forget machine",false,()->{GymStore.forget(this,d.address());gym();});
        button("Cancel",false,this::gym);
    }
    private void live(){
        recording=true;
        page("Gym workout","Starting…");
        var clock=u.heading(body,"",true);
        var metrics=u.note(body,"",14);
        var end=button("Finish workout",true,()->startService(new Intent(this,GymService.class).setAction(GymService.FINISH)));
        tick=new Runnable(){public void run(){
            if(!visible)return;
            if(!GymService.active){gym();return;}
            u.set(status,GymService.message);
            long elapsed=GymService.started==0?0:(SystemClock.elapsedRealtime()-GymService.started)/1000;
            u.set(clock,String.format(Locale.getDefault(),"%d:%02d",elapsed/60,elapsed%60));
            u.set(metrics,GymService.metrics);end.setEnabled(!GymService.message.startsWith("Saving"));
            main.postDelayed(this,750);
        }};
        main.postDelayed(tick,400);
    }
    private Runnable tick=()->{};
    private boolean permissions(){
        if(MeterService.allowed(this))return true;
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},51);
        return false;
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] grants){
        super.onRequestPermissionsResult(code,p,grants);
        if(code==51)main.post(()->{
            if(!visible)return;
            if(MeterService.allowed(this))scan(false);else status.setText("Allow Nearby devices in Android settings to scan.");
        });
    }
    private String suffix(String address){return address.substring(Math.max(0,address.length()-5));}
    private void scan(boolean expanded){
        if(!permissions())return;
        page("Nearby equipment","Scanning near this phone…");
        var group=u.group(body,12);
        found.clear();
        int g=generation;
        var callback=new ScanCallback(){
            @Override public void onScanResult(int type,ScanResult result){
                if(scanner==null||generation!=g||!result.isConnectable())return;
                var dev=result.getDevice();var record=result.getScanRecord();
                if(record==null)return;
                var uuids=record.getServiceUuids();
                boolean ftms=uuids!=null&&uuids.contains(new ParcelUuid(FitnessData.SERVICE));
                String name=record.getDeviceName();
                if(!ftms&&(!expanded||name==null)||!found.add(dev.getAddress()))return;
                String title=name==null?"Fitness machine":name;
                u.row(group,R.drawable.ic_link,ACCENT,title,(ftms?"Fitness machine":"Check support")+" · "+suffix(dev.getAddress()),
                    v->check(dev,title));
            }
            @Override public void onScanFailed(int error){if(g==generation){stopScan();status.setText("Scan unavailable. Wait a moment and retry.");}}
        };
        scanCallback=callback;
        try{
            var adapter=getSystemService(BluetoothManager.class).getAdapter();
            scanner=adapter.getBluetoothLeScanner();
            scanner.startScan(callback);main.postDelayed(stop,10000);
        }catch(RuntimeException e){stopScan();status.setText("Turn on Bluetooth and allow Nearby devices.");}
        button("Scan again",false,()->scan(expanded));
        if(!expanded)button("Show other Bluetooth devices",false,()->scan(true));
        button("Back to workout",false,this::gym);
    }
    private ScanCallback scanCallback;
    private void stopScan(){
        main.removeCallbacks(stop);
        if(scanner==null)return;
        try{scanner.stopScan(scanCallback);}catch(RuntimeException ignored){}
        scanner=null;
        status.setText(found.isEmpty()?"No equipment found. Wake the machine and enable Bluetooth sharing.":"Select the machine you are using.");
    }
    private void disconnect(){
        main.removeCallbacks(timeout);var old=probe;probe=null;
        if(old!=null)try{old.close();}catch(RuntimeException ignored){}
    }
    private void check(BluetoothDevice device,String name){
        page("Check equipment","Checking "+name+"…");
        button("Back to workout",false,this::gym);
        var callbacks=new BluetoothGattCallback(){
            @Override public void onConnectionStateChange(BluetoothGatt g,int result,int next){
                if(g!=probe)return;
                try{if(result==0&&next==BluetoothProfile.STATE_CONNECTED&&g.discoverServices())return;}
                catch(RuntimeException ignored){}
                timeout.run();
            }
            @Override public void onServicesDiscovered(BluetoothGatt g,int result){
                if(g!=probe)return;
                var service=g.getService(FitnessData.SERVICE);
                var matches=new ArrayList<String>();
                if(result==0&&service!=null)for(var entry:FitnessData.DATA.entrySet()){
                    var ch=service.getCharacteristic(entry.getValue());
                    if(ch!=null&&(ch.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)!=0)matches.add(entry.getKey());
                }
                disconnect();
                if(matches.isEmpty()){status.setText("No supported fitness data found. Check Bluetooth sharing on the machine.");return;}
                page("Choose equipment",name+" · "+suffix(device.getAddress()));
                for(String kind:matches){
                    var d=new GymStore.Machine(device.getAddress(),name,kind,FitnessData.TWO_DAYS,0);
                    if(matches.size()==1){ready(d,false);return;}
                    button(FitnessData.NAMES.get(kind),false,()->ready(d,false));
                }
                button("Cancel",false,DevicesActivity.this::gym);
            }
        };
        try{
            probe=device.connectGatt(this,false,callbacks,BluetoothDevice.TRANSPORT_LE,BluetoothDevice.PHY_LE_1M_MASK,main);
            main.postDelayed(timeout,18000);
        }catch(RuntimeException e){timeout.run();}
    }
}
