package dev.loor.night;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Intent;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import static dev.loor.night.NightUi.*;

@SuppressLint("MissingPermission")
public final class AirActivity extends Activity {
    private final Handler h=new Handler(Looper.getMainLooper());
    private NightUi u;
    private TextView state,statusBadge,delivery,scan,stop,test,record,verify;
    private TextView alarms,syncSummary,summaryNote,journal;
    private LinearLayout nights;
    private ImageView more;
    private Switch automatic;
    private boolean pendingAlarm,pendingNights,drawing;
    private LinearLayout devices,scanHelp,checks;
    private EditText pin;
    private BluetoothLeScanner scanner;
    private ScanCallback callback;
    private String local="";
    private final Set<String> found=new HashSet<>();
    private final Runnable refresh=new Runnable(){public void run(){render();h.postDelayed(this,650);}};
    private TextView button(LinearLayout body,String title,boolean primary,Runnable run){
        TextView v=u.button(title,primary);v.setOnClickListener(x->run.run());
        body.addView(v,u.full(10));return v;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        var root=u.stack(false);u.insets(root);
        more=u.overflow("ResMed CPAP",menu->menu.add("Forget in BodyReadout","Removes the pairing. Saved readings stay.",this::forget));
        u.topBar(root,"ResMed CPAP",u.beside(
            u.info("ResMed CPAP","Works with the ResMed AirSense 11. Experimental, for research only."),more),null);
        ScrollView scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        var body=u.stack(false);scroll.addView(body);u.pad(body,20,10);
        var card=u.group(body,4);u.pad(card,16,14);
        var head=u.stack(true);
        state=u.text("",NightUi.BODY+1,INK,true);
        head.addView(state,new LinearLayout.LayoutParams(0,-2,1));
        statusBadge=u.badge("",SOFT);
        var blp=u.size(-2,-2);blp.leftMargin=u.dp(8);
        head.addView(statusBadge,blp);
        card.addView(head,u.full(0));
        delivery=u.note(card,"",8);

        pin=u.field("4-digit code on machine");
        pin.setSaveEnabled(false);pin.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        pin.setSingleLine(true);
        pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
        body.addView(pin,u.full(12));
        verify=button(body,"Verify code",true,()->{
            if(!TextUtils.isDigitsOnly(pin.getText())||pin.length()!=4){pin.setError("Enter all four digits");return;}
            byte[] code=new byte[4];for(int i=0;i<4;i++)code[i]=(byte)pin.getText().charAt(i);
            pin.setText("");AirService.enter(code);render();
        });
        stop=u.stopButton("Stop recording",true);
        stop.setOnClickListener(x->{
            if(callback!=null){endScan();local="Scan stopped";}else {AirSchedule.skipTonight(this);stopService(new Intent(this,AirService.class));}
            render();
        });
        body.addView(stop,u.full(10));
        checks=u.actionLine(body,10,350);
        test=u.button("60-second check",true);test.setOnClickListener(x->resumeSaved(true));
        record=u.button("Record live",false);record.setContentDescription("Record live session");
        record.setOnClickListener(x->resumeSaved(false));
        boolean across=checks.getOrientation()==LinearLayout.HORIZONTAL;
        checks.addView(test,across?new LinearLayout.LayoutParams(0,-1,1):u.full(0));
        var next=across?new LinearLayout.LayoutParams(0,-1,1):u.full(8);
        if(across)next.leftMargin=u.dp(10);
        checks.addView(record,next);
        syncSummary=button(body,"Sync nightly summary",false,()->{
            if(!permission())return;
            local="";AirService.fetch(this);render();
        });
        summaryNote=u.note(body,"",8);
        journal=button(body,"Open journal",false,()->PhoneHost.openDashboard(this,"journal"));
        nights=u.group(body,12);
        // The switch always shows what is saved. It only stays on once the confirmation and permissions are done.
        automatic=u.toggleRow(nights,R.drawable.ic_moon,"Automatic nights","10 PM to 9 AM · Keep your phone plugged in nearby",false,(v,on)->{
            if(drawing)return;
            configureNights();render();
        });
        alarms=button(body,"Allow alarms to fix automatic nights",true,this::allowAlarms);
        scan=button(body,"Look for my machine",true,this::scan);
        devices=u.group(body,12);devices.setVisibility(View.GONE);
        scanHelp=u.stack(false);body.addView(scanHelp,u.full(0));
        u.note(scanHelp,"Stay near the machine while it’s on and idle. Pairing can disconnect myAir.",10);
        u.note(body,"BodyReadout only reads. It never starts, stops or changes your therapy.",10);
        setContentView(root);
    }
    private void forget(){
        if(AirService.active||callback!=null)return;
        var dlg=new AlertDialog.Builder(this)
            .setTitle("Forget local pairing?").setMessage("This removes the pairing from BodyReadout only. Saved readings stay on your devices.")
            .setPositiveButton("Forget",(d,w)->{
                AirSchedule.set(this,false);
                AirStore.prefs(this).edit().remove("box").remove("iv").remove("address").remove("tested").apply();
                AirService.state="";local="Local pairing removed";render();
            }).setNegativeButton("Cancel",null).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dlg.show();
    }
    private void visible(View v,boolean on){v.setVisibility(on?View.VISIBLE:View.GONE);}
    private void render(){
        var p=AirStore.prefs(this);
        boolean saved=p.contains("box"),running=AirService.active,searching=callback!=null,free=!running&&!searching;
        String detail=running||local.isEmpty()?AirService.state:local;
        u.set(state,detail.isEmpty()?(saved?"Ready to check":"Ready to scan"):detail);
        if(running)u.styleBadge(statusBadge,"Recording",ACCENT);
        else if(searching)u.styleBadge(statusBadge,"Scanning",ACCENT);
        else if(saved&&AirSchedule.enabled(this)&&!AirSchedule.permitted(this))u.styleBadge(statusBadge,"Fix",WARN);
        else if(saved&&AirSchedule.enabled(this))u.styleBadge(statusBadge,"On",ACCENT);
        else u.styleBadge(statusBadge,"Off",SOFT);

        int queued=AirStore.pending(this).length;
        String note=queued>0?queued+(PhoneHost.LOCAL?" waiting to be saved":" waiting for your Mac"):
            p.contains("ack")?(PhoneHost.LOCAL?"Saved on this phone":"Saved on your Mac"):"";
        if(!PhoneHost.LOCAL&&!getSharedPreferences("mac",0).contains("token"))note="Connect your Mac on the Today screen to send readings.";
        if(p.getBoolean("storageError",false))note="Storage problem · Some samples were lost";
        u.set(delivery,note);visible(delivery,!note.isEmpty());
        visible(scanHelp,!saved);visible(scan,free&&!saved);visible(checks,free&&saved);visible(record,p.getBoolean("tested",false));
        boolean checked=saved&&p.getBoolean("tested",false);
        visible(syncSummary,checked&&!searching&&AirService.canRead());
        String status=p.getString("summaryStatus","Sync near your machine to read AHI and leak.");
        if(status.equals("Summary received")&&p.contains("summaryFile")){
            status+=p.getString("summaryFile","").equals(p.getString("summaryAck",""))?
                (PhoneHost.LOCAL?" · Saved on this phone":" · Saved on your Mac"):(PhoneHost.LOCAL?" · Waiting to be saved":" · Waiting for your Mac");
        }
        u.set(summaryNote,status);visible(summaryNote,checked);
        boolean scheduled=AirSchedule.enabled(this);
        visible(journal,PhoneHost.LOCAL&&free&&(p.contains("ack")||p.contains("summaryAck")));
        visible(nights,checked);visible(alarms,checked&&scheduled&&!AirSchedule.permitted(this));
        drawing=true;automatic.setChecked(scheduled);drawing=false;
        visible(devices,!running&&!saved&&devices.getChildCount()>0);visible(stop,!free);visible(more,free&&saved);
        u.set(stop,searching?"Stop scan":AirService.summaryActive()?"Cancel sync":"Stop recording");
        visible(pin,AirService.needPin);visible(verify,AirService.needPin);
        if(!AirService.needPin&&pin.length()>0)pin.setText("");
    }
    private boolean permission(){
        if(MeterService.allowed(this))return true;
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.BLUETOOTH_SCAN},44);
        return false;
    }
    @Override public void onRequestPermissionsResult(int id,String[] permissions,int[] results){
        super.onRequestPermissionsResult(id,permissions,results);
        if(id==45){
            boolean resume=pendingNights&&AirSchedule.notifications(this);pendingNights=false;
            if(resume){local="";configureNights();render();return;}
            local=getSystemService(NotificationManager.class).areNotificationsEnabled()?"Notifications allowed · Ready":"Allow notifications for long recordings";
        }else if(MeterService.allowed(this)){
            if(!AirStore.prefs(this).contains("box")){scan();return;}
            local="Nearby devices allowed · Ready";
        }else local="Allow Nearby devices to continue";
        render();
    }
    private void scan(){
        if(!permission())return;
        devices.removeAllViews();devices.setVisibility(View.GONE);found.clear();local="Scanning for ResMed · 15 seconds";
        try{
            var adapter=getSystemService(BluetoothManager.class).getAdapter();
            if(adapter==null||!adapter.isEnabled()){local="Turn on Bluetooth";return;}
            // Already-bonded devices may not advertise while myAir is connected.
            for(var d:getSystemService(BluetoothManager.class).getConnectedDevices(BluetoothProfile.GATT))
                if(matches(d.getName()))found(d,"Connected on phone");
            for(var d:adapter.getBondedDevices())if(matches(d.getName()))found(d,"Paired on phone");
            scanner=adapter.getBluetoothLeScanner();
            callback=new ScanCallback(){
                @Override public void onScanResult(int type,ScanResult result){
                    if(callback!=this)return;
                    try{
                        var adv=result.getScanRecord();
                        if(adv!=null&&(matches(adv.getDeviceName())||
                            (adv.getServiceUuids()!=null&&adv.getServiceUuids().contains(new ParcelUuid(Air11.SERVICE)))))
                            found(result.getDevice(),"Nearby");
                    }catch(SecurityException e){endScan();local="Nearby access lost";}
                }
                @Override public void onScanFailed(int error){
                    if(callback==this){endScan();local="Scan unavailable · Try again shortly";}
                }
            };
            scanner.startScan(callback);
            h.postDelayed(scanDone,15000);
        }catch(RuntimeException e){endScan();local="Check Bluetooth permissions";}
        render();
    }
    private boolean matches(String name){
        if(name==null)return false;
        String n=name.toLowerCase(Locale.ROOT);
        return Air11.DEVICE.matchesPrefix(n);
    }
    private void found(BluetoothDevice d,String label){
        String addr=d.getAddress();if(!found.add(addr))return;
        local="ResMed candidate found · No changes";
        String name=d.getName();
        String title=(name==null||name.isBlank())?"ResMed Air11":name;
        devices.setVisibility(View.VISIBLE);
        u.row(devices,R.drawable.ic_breath,ACCENT,title,label+" · …"+addr.substring(addr.length()-5),v->{
            endScan();render();
            var dlg=new AlertDialog.Builder(this).setTitle("Pair with this Air11?")
                .setMessage("A new pairing may replace myAir’s Bluetooth connection. Only continue with your own idle Air11 in pairing mode. Expect a four-digit code on the machine. Cancel to keep your current setup.")
                .setPositiveButton("Pair & check",(dlg2,w)->start(addr,true,true)).setNegativeButton("Cancel",null).create();
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dlg.show();
        });
    }
    private final Runnable scanDone=()->{
        endScan();local=found.isEmpty()?"No ResMed found · myAir may already be connected":"Found "+found.size()+" candidate(s) · No changes";render();
    };
    private void endScan(){
        h.removeCallbacks(scanDone);
        if(scanner!=null&&callback!=null)try{scanner.stopScan(callback);}catch(RuntimeException ignored){}
        callback=null;scanner=null;
    }
    private void configureNights(){
        if(AirSchedule.enabled(this)){
            AirSchedule.set(this,false);
            local="Automatic nights off";
            render();return;
        }
        if(!permission())return;
        if(!AirSchedule.notifications(this)){
            local="Allow notifications so you can always stop a recording.";
            pendingNights=true;
            if(Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},45);
            render();return;
        }
        var dlg=new AlertDialog.Builder(this).setTitle("Turn on automatic nights?")
            .setMessage("Records your CPAP from 10 PM to 9 AM, starting tonight, and reads daily summaries at 9:05 AM and 1:15 PM. Saved "+(PhoneHost.LOCAL?"on this phone":"on your Mac")+". It never starts therapy or the microphone. Stop skips the rest of the night.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Turn on",(d,w)->{
                if(AirSchedule.permitted(this)){enableNights();return;}
                allowAlarms();
            }).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dlg.show();
    }
    private void allowAlarms(){
        try{
            pendingAlarm=true;
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                android.net.Uri.parse("package:"+getPackageName())));
        }catch(RuntimeException e){
            pendingAlarm=false;local="Allow Alarms & reminders for BodyReadout in Android settings";render();
        }
    }
    private void enableNights(){
        pendingAlarm=false;local="";
        if(AirSchedule.permitted(this)){
            AirSchedule.set(this,true);
            if(AirSchedule.enabled(this)&&!AirService.active&&AirService.state.isEmpty())AirService.state="Automatic nights on · 10 PM – 9 AM";
        }else local="Allow Alarms & reminders to turn on automatic nights";
        render();
    }
    private void resumeSaved(boolean test){start(AirStore.prefs(this).getString("address",""),false,test);}
    private void start(String address,boolean first,boolean test){
        if(!permission()||AirService.active)return;
        if(!test&&!getSystemService(NotificationManager.class).areNotificationsEnabled()){
            local="Enable notifications to keep the stop control available.";
            if(Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},45);
            return;
        }
        local="";AirService.state="Connecting…";
        try{startForegroundService(new Intent(this,AirService.class).putExtra("address",address)
            .putExtra("pair",first).putExtra("test",test));}
        catch(RuntimeException e){local="Could not start · Reopen BodyReadout";}
    }
    @Override public void onResume(){super.onResume();if(pendingAlarm)enableNights();refresh.run();PressureSync.retry(this);}
    @Override public void onPause(){super.onPause();pin.setText("");h.removeCallbacks(refresh);if(callback!=null){endScan();local="Scan paused";}}
}
