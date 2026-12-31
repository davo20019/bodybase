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
    private GuestControl guest;
    private CuffRingPanel comparison;
    private CuffReview review;
    private LinearLayout candidates,extras,tabs,readings,investigate,display;
    private ImageView more;
    private TextView blocked;
    private int tab;
    private String shown;
    private TextView status,statusBadge,summary,mainButton,stopSearchBtn,details,warning,retry,guide,resume,candidatesHeading;
    private final Set<String> found=new HashSet<>();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private boolean scanning;
    private String message="";
    private final Runnable tick=new Runnable(){
        @Override public void run(){render();handler.postDelayed(this,1100);}
    };
    private void clearCandidates(){
        candidates.removeAllViews();
        candidates.setVisibility(View.GONE);
        candidatesHeading.setVisibility(View.GONE);
    }
    @Override public void onCreate(Bundle bundle){
        super.onCreate(bundle);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui=new NightUi(this);
        LinearLayout root=ui.stack(false);ui.insets(root);
        more=ui.overflow("Blood pressure",menu->menu.add("Pause cuff import","Readings stay on the cuff until you resume.",this::pauseImport));
        ui.topBar(root,"Blood pressure",more,()->{
            if(isTaskRoot())startActivity(new Intent(this,MainActivity.class));
            finish();
        });
        ScrollView scroller=new ScrollView(this);scroller.setVerticalScrollBarEnabled(false);
        root.addView(scroller,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout page=ui.stack(false);ui.pad(page,20,10);scroller.addView(page);
        tab=bundle==null?0:bundle.getInt("tab");
        if(PhoneHost.LOCAL){
            ui.tabs(page,0,new String[]{"Readings","Investigate"},tab,i->{tab=i;render();scroller.scrollTo(0,0);});
            tabs=(LinearLayout)page.getChildAt(0);
        }
        readings=ui.stack(false);page.addView(readings,ui.full(0));
        LinearLayout body=readings;
        display=ui.stack(false);body.addView(display,ui.full(0));
        LinearLayout card=ui.group(body,10);ui.pad(card,16,14);
        var head=ui.stack(true);
        status=ui.text("",NightUi.BODY+1,INK,true);
        head.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        statusBadge=ui.badge("",SOFT);
        var blp=ui.size(-2,-2);blp.leftMargin=ui.dp(8);
        head.addView(statusBadge,blp);
        card.addView(head,ui.full(0));
        summary=ui.note(card,"",6);
        details=ui.note(card,"",6);
        warning=ui.text("",14,WARN,false);card.addView(warning,ui.full(8));
        guide=ui.note(body,"",12);
        mainButton=ui.button("Find cuff",true);body.addView(mainButton,ui.full(12));
        mainButton.setOnClickListener(v->action());
        stopSearchBtn=ui.stopButton("Stop search",true);body.addView(stopSearchBtn,ui.full(12));
        stopSearchBtn.setOnClickListener(v->action());
        resume=ui.button("Resume cuff import",false);
        body.addView(resume,ui.full(10));
        resume.setOnClickListener(v->{
            if(Listen.running||!CuffService.allowed(this))return;
            BluetoothAdapter a=getSystemService(BluetoothManager.class).getAdapter();
            String address=PressureSync.prefs(this).getString("address",null);
            if(a==null||!a.isEnabled()){message="Turn on Bluetooth first.";return;}
            if(address==null||a.getRemoteDevice(address).getBondState()!=BluetoothDevice.BOND_BONDED){
                message="Pair again using Find cuff.";return;
            }
            clearCandidates();message="";
            CuffService.start(this,address);
        });
        candidatesHeading=ui.heading(body,"Found cuffs",false);candidatesHeading.setVisibility(View.GONE);
        candidates=ui.group(body,10);candidates.setVisibility(View.GONE);
        retry=ui.button((PhoneHost.LOCAL?"Try again":"Send to Mac now"),false);body.addView(retry,ui.full(10));
        retry.setOnClickListener(v->{PressureSync.retry(this);Toast.makeText(this,"Trying again",Toast.LENGTH_SHORT).show();});
        guest=new GuestControl(ui,body);
        if(PhoneHost.LOCAL){
            var prefs=PressureSync.prefs(this);
            extras=ui.stack(false);body.addView(extras,ui.full(0));
            var prompts=ui.group(extras,10);
            ui.toggleRow(prompts,R.drawable.ic_health,"Watch ECG prompt",
                "After an irregular pulse flag",
                prefs.getBoolean("watchEcg",true),(v,on)->{
                    prefs.edit().putBoolean("watchEcg",on).apply();
                    if(comparison!=null)comparison.promptsChanged();
                });
            ui.row(prompts,R.drawable.ic_health,ACCENT,"Test watch prompt",
                "Saves nothing",v->{
                    if(GuestMode.get(this).state().active())return;
                    WatchControl.cuff(this,0);
                    Toast.makeText(this,"Check your watch for the test",Toast.LENGTH_SHORT).show();
                });
            investigate=ui.stack(false);page.addView(investigate,ui.full(0));
            ui.note(investigate,"This can’t confirm or rule out an arrhythmia. Don’t delay urgent care.",12).setTextColor(INK);
            blocked=ui.note(investigate,"",10);
            review=new CuffReview(ui,investigate);
            comparison=new CuffRingPanel(ui,investigate);
        }
        setContentView(root);
    }
    private void render(){
        guest.refresh();
        SharedPreferences p=PressureSync.prefs(this);
        // Investigation tools only make sense once a cuff has been set up here.
        boolean known=p.contains("address")||p.contains("delivered");
        boolean digging=known&&PhoneHost.LOCAL&&tab==1;
        readings.setVisibility(digging?View.GONE:View.VISIBLE);
        if(PhoneHost.LOCAL){
            tabs.setVisibility(known?View.VISIBLE:View.GONE);
            extras.setVisibility(known?View.VISIBLE:View.GONE);
            investigate.setVisibility(digging?View.VISIBLE:View.GONE);
            // A paused or guest session must end even while its tab is out of sight.
            boolean open=review.visible();
            if(digging||(known&&!open))review.refresh();
            if(digging)comparison.refresh();
            ui.set(blocked,open?"":"Not shown during Guest Mode or while the phone server is paused.");
        }
        String state=CuffService.state;
        boolean active=!state.isEmpty(), enabled=p.getBoolean("enabled",false);
        int pending=PressureSync.count(this);
        ui.set(status,scanning?"Searching nearby…":active?state:p.contains("address")?"Automatic import paused":"No cuff connected");
        if(scanning)ui.styleBadge(statusBadge,"Searching",ACCENT);
        else if(active)ui.styleBadge(statusBadge,"On",ACCENT);
        else if(enabled)ui.styleBadge(statusBadge,"Fix",WARN);
        else ui.styleBadge(statusBadge,"Off",SOFT);

        var last=Latest.get(this,"pressure");
        String when=last==null?"":Latest.when(this,last.at()),now=last==null?"":last.value()+when;
        if(!now.equals(shown)){
            shown=now;display.removeAllViews();
            if(last!=null)ui.readout(display,tabs==null?0:10,last.value(),"","mmHg",when)
                .setContentDescription(last.value().replace("/"," over ")+" mmHg. "+when);
        }
        ui.set(summary,pending>0?pending+(PhoneHost.LOCAL?" not in your history yet":" waiting for your Mac"):last==null?"No readings yet":"");
        // Only a wrong clock is worth reading about.
        ui.set(details,active&&!p.getBoolean("clockSet",false)?"The cuff’s clock isn’t set yet. Take one reading nearby.":"");
        details.setVisibility(details.length()==0?View.GONE:View.VISIBLE);
        String issue=p.getBoolean("storageError",false)?"Check free storage. A reading could not be saved.":
            !message.isEmpty()?message:p.getString("issue","");
        String reason=p.getString("skipReason","");
        if(!reason.isEmpty())issue+=(issue.isEmpty()?"":"\n")+"Reading skipped. "+reason;
        ui.set(warning,issue);warning.setVisibility(issue.isEmpty()?View.GONE:View.VISIBLE);
        mainButton.setVisibility(!scanning&&!active?View.VISIBLE:View.GONE);
        stopSearchBtn.setVisibility(scanning?View.VISIBLE:View.GONE);
        more.setVisibility(active&&!scanning?View.VISIBLE:View.GONE);
        ui.set(guide,active?"":"Hold START on the cuff until Pr appears, then tap Find cuff. Works with the A&D UA-651BLE.");
        retry.setVisibility(pending==0?View.GONE:View.VISIBLE);
        resume.setVisibility(!scanning&&!active&&p.contains("address")&&CuffService.allowed(this)&&!Listen.running?View.VISIBLE:View.GONE);
        mainButton.setEnabled(!Listen.running);
        if(Listen.running&&!active)ui.set(guide,"Stop night listening before setting up the cuff.");
        guide.setVisibility(guide.length()==0?View.GONE:View.VISIBLE);
    }
    private void pauseImport(){
        if(!CuffService.state.isEmpty()){startService(new Intent(this,CuffService.class).setAction("pause"));message="";}
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("tab",tab);super.onSaveInstanceState(out);}
    private void action(){
        if(scanning){stopSearch();clearCandidates();message="";render();return;}
        if(!CuffService.state.isEmpty())return;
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
        message="";found.clear();clearCandidates();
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
        candidatesHeading.setVisibility(View.VISIBLE);
        candidates.setVisibility(View.VISIBLE);
        ui.row(candidates,R.drawable.ic_health,ACCENT,label,address.substring(12),v->{
            stopSearch();
            var dlg=new AlertDialog.Builder(this).setTitle("Use this UA-651BLE?")
                .setMessage(title+(PhoneHost.LOCAL?"\n\nEnable background collection from this cuff on this phone?":"\n\nConfirm this is your cuff. Enable background collection and send its readings to your paired Mac?"))
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Pair and listen",(dialog,which)->{
                    if(!CuffService.allowed(this)||Listen.running)return;
                    clearCandidates();message="";
                    PressureSync.prefs(this).edit().remove("issue").remove("skipped").remove("skipReason").apply();
                    try{CuffService.start(this,address);}catch(RuntimeException e){message="Could not start. Check Nearby devices.";}
                }).create();
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dlg.show();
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
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==CuffReview.PICK&&result==RESULT_OK&&review!=null)review.load(data);
    }
    @Override public void onResume(){super.onResume();handler.post(tick);PressureSync.retry(this);}
    @Override public void onPause(){handler.removeCallbacks(tick);if(review!=null)review.pause();if(comparison!=null)comparison.pause();super.onPause();}
    @Override public void onStop(){stopSearch();super.onStop();}
}
