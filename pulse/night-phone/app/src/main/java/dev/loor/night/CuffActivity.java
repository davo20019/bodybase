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
import static dev.loor.night.NightUi.*;

/** User-initiated setup. Advertisements never authorize a device by themselves. */
@SuppressLint("MissingPermission")
public final class CuffActivity extends Activity {
    private NightUi ui;
    private LinearLayout candidates;
    private TextView status,summary,mainButton,details,warning,retry,guide,resume;
    private final Set<String> found=new HashSet<>();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private boolean scanning;
    private String message="";
    private final Runnable tick=new Runnable(){
        @Override public void run(){render();handler.postDelayed(this,1100);}
    };
    @Override public void onCreate(Bundle bundle){
        super.onCreate(bundle);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui=new NightUi(this);
        LinearLayout root=ui.stack(false);ui.insets(root);
        ScrollView scroller=new ScrollView(this);
        root.addView(scroller,ui.full(0));
        LinearLayout body=ui.stack(false);ui.pad(body,20,20);scroller.addView(body);
        TextView back=ui.text("‹   Health data",16,MINT,true);
        back.setMinHeight(ui.dp(48));back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v->{if(isTaskRoot())startActivity(new Intent(this,MainActivity.class).putExtra("health",true));finish();});
        body.addView(back,ui.full(0));
        ui.heading(body,"Blood pressure",true);
        ui.note(body,"A&D UA-651BLE   ·   Bluetooth",6);
        LinearLayout card=ui.group(body,22);ui.pad(card,18,18);
        status=ui.text("",18,MINT,true);card.addView(status,ui.full(0));
        summary=ui.note(card,"",9);
        details=ui.note(card,"",9);
        warning=ui.text("",14,SUN,false);card.addView(warning,ui.full(8));
        guide=ui.note(body,"",20);
        mainButton=ui.button("",0,true);body.addView(mainButton,ui.full(20));
        mainButton.setOnClickListener(v->action());
        resume=ui.button("Resume paired cuff",R.drawable.ic_refresh,false);
        body.addView(resume,ui.full(10));
        resume.setOnClickListener(v->{
            if(Listen.running||!CuffService.allowed(this))return;
            BluetoothAdapter a=getSystemService(BluetoothManager.class).getAdapter();
            String address=PressureSync.prefs(this).getString("address",null);
            if(a==null||!a.isEnabled()){message="Turn on Bluetooth first.";return;}
            if(address==null||a.getRemoteDevice(address).getBondState()!=BluetoothDevice.BOND_BONDED){
                message="Pair again using Find cuff.";return;
            }
            candidates.removeAllViews();message="";
            CuffService.start(this,address);
        });
        candidates=ui.stack(false);body.addView(candidates,ui.full(0));
        retry=ui.button("Retry Mac sync",R.drawable.ic_refresh,false);body.addView(retry,ui.full(12));
        retry.setOnClickListener(v->{PressureSync.retry(this);Toast.makeText(this,"Retry requested",Toast.LENGTH_SHORT).show();});
        ui.heading(body,"How syncing works",false);
        ui.note(body,"The Pixel sets the cuff clock after pairing and listens for saved measurements in the background. Keep Bluetooth on and your Pixel near the cuff when you finish.",8);
        ui.note(body,"Readings wait privately on this phone until your paired Mac confirms receipt over Wi-Fi. Pausing Bluetooth does not erase or cancel queued uploads.",13);
        setContentView(root);
    }
    private void render(){
        SharedPreferences p=PressureSync.prefs(this);
        String state=CuffService.state;
        boolean active=!state.isEmpty(), enabled=p.getBoolean("enabled",false);
        int pending=PressureSync.count(this);
        ui.set(status,scanning?"Searching nearby…":active?state:enabled?"Listener paused":"Set up your cuff");
        ui.set(summary,pending>0?pending+" waiting for Mac":p.contains("delivered")?"Mac confirmed delivery":"No readings received yet");
        ui.set(details,p.getBoolean("clockSet",false)?"Cuff clock synced":"Cuff clock sync unconfirmed");
        String issue=p.getBoolean("storageError",false)?"Check free storage. A reading could not be saved.":
            !message.isEmpty()?message:p.getString("issue","");
        if(p.getBoolean("skipped",false))issue+=(issue.isEmpty()?"":"\n")+"A reading was skipped because the result or time was invalid.";
        ui.set(warning,issue);warning.setVisibility(issue.isEmpty()?View.GONE:View.VISIBLE);
        ui.set(mainButton,scanning?"Stop search":active?"Pause cuff listener":"Find cuff");
        ui.set(guide,active?"You can close Pulse Night. Only this paired cuff can send readings.":
            "Hold START on the cuff until Pr appears, then release it. Tap Find cuff, select your monitor and confirm pairing if Android asks.");
        retry.setVisibility(pending==0?View.GONE:View.VISIBLE);
        resume.setVisibility(!scanning&&!active&&p.contains("address")&&CuffService.allowed(this)&&!Listen.running?View.VISIBLE:View.GONE);
        mainButton.setEnabled(!Listen.running||active);
        if(Listen.running&&!active)ui.set(guide,"Stop night listening before setting up the cuff.");
    }
    private void action(){
        if(scanning){stopSearch();candidates.removeAllViews();message="";render();return;}
        if(!CuffService.state.isEmpty()){
            startService(new Intent(this,CuffService.class).setAction("pause"));message="";return;
        }
        if(Listen.running)return;
        if(!CuffService.allowed(this)){
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},77);
        }else search();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==77){
            if(CuffService.allowed(this)&&!Listen.running)search();
            else message="Allow Nearby devices in Android app permissions.";
        }
    }
    private final Runnable timeout=()->{stopSearch();message=found.isEmpty()?"No cuff found. Try Pr mode again.":"Choose your cuff below or search again.";render();};
    private void search(){
        if(scanning)return;
        message="";found.clear();candidates.removeAllViews();
        BluetoothAdapter adapter=getSystemService(BluetoothManager.class).getAdapter();
        if(adapter==null||!adapter.isEnabled()){message="Turn on Bluetooth and try again.";render();return;}
        try{
            scanner=adapter.getBluetoothLeScanner();
            if(scanner==null)throw new IllegalStateException();
            scanning=true;
            scanner.startScan(Collections.singletonList(new ScanFilter.Builder()
                .setServiceUuid(new ParcelUuid(CuffService.BP)).build()),
                new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback);
            handler.postDelayed(timeout,45000);
            String known=PressureSync.prefs(this).getString("address","");
            for(BluetoothDevice d:adapter.getBondedDevices()){
                String name=d.getName();
                if(known.equals(d.getAddress())||(name!=null&&name.toUpperCase(Locale.ROOT).contains("UA-651")))add(d);
            }
        }catch(RuntimeException e){stopSearch();message="Check Bluetooth and Nearby devices.";}
        render();
    }
    private void add(BluetoothDevice device){
        String address=device.getAddress();
        if(!found.add(address))return;
        String label=device.getName();
        if(label==null||label.isBlank())label="Blood pressure cuff";
        String title=label+"  ·  "+address.substring(12);
        TextView item=ui.button(title,0,false);candidates.addView(item,ui.full(10));
        item.setOnClickListener(v->{
            stopSearch();
            new AlertDialog.Builder(this).setTitle("Use this UA-651BLE?")
                .setMessage(title+"\n\nConfirm this is your cuff. Enable background collection and send its readings to your paired Mac?")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Pair and listen",(dialog,which)->{
                    if(!CuffService.allowed(this)||Listen.running)return;
                    candidates.removeAllViews();message="";
                    PressureSync.prefs(this).edit().remove("issue").remove("skipped").apply();
                    try{CuffService.start(this,address);}catch(RuntimeException e){message="Could not start. Check Nearby devices.";}
                }).show();
        });
    }
    private final ScanCallback callback=new ScanCallback(){
        @Override public void onScanResult(int type,ScanResult result){
            if(scanning&&CuffService.allowed(CuffActivity.this))add(result.getDevice());
        }
        @Override public void onScanFailed(int code){stopSearch();message="Search interrupted. Wait a few seconds and try again.";}
    };
    private void stopSearch(){
        scanning=false;handler.removeCallbacks(timeout);
        if(scanner!=null)try{scanner.stopScan(callback);}catch(RuntimeException ignored){}
        scanner=null;
    }
    @Override public void onResume(){super.onResume();handler.post(tick);PressureSync.retry(this);}
    @Override public void onPause(){handler.removeCallbacks(tick);super.onPause();}
    @Override public void onStop(){stopSearch();super.onStop();}
}
