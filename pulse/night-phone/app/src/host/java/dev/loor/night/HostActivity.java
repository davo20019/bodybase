package dev.loor.night;

import android.app.*;
import android.content.Intent;
import android.os.*;
import android.net.*;
import java.net.Inet4Address;
import org.json.JSONObject;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.util.concurrent.*;

public final class HostActivity extends Activity {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private NightUi ui;
    private LinearLayout panel,barSlot;
    private TextView status;
    private WebView browser;
    private ProgressBar loading;
    private Presentation display;
    private final Handler main=new Handler(Looper.getMainLooper());
    private TextView access,storage;
    private ImageView pairingCode;
    private NightUi.Row location,watchRow,computerRow,backupRow;
    private LinearLayout shareOptions;
    private AssistantClients clients,temporaryClients;
    private Network network;
    private String address;
    private int session;
    private boolean visible;
    private String permissions;
    private final Runnable activityCheck=new Runnable(){
        public void run(){
            if(network==null)return;
            int generation=session;
            worker.execute(()->{
                String result=PhoneHost.call(HostActivity.this,"access_status");
                runOnUiThread(()->{
                    if("trusted".equals(result)){
                        if(session!=generation||!visible){
                            worker.execute(()->PhoneHost.call(HostActivity.this,"pause_trusted"));
                            return;
                        }
                        String ip=address;
                        stopSharing();
                        startTrusted(ip);
                        return;
                    }
                    if(session!=generation||!visible)return;
                    if("expired".equals(result)){
                        stopSharing();
                        details.setText("Pairing expired. Start a new session to try again.");
                        return;
                    }
                    if(!result.isEmpty()){
                        try{
                            var info=new JSONObject(result);
                            long last=info.getLong("last");
                            hidePairingCode();
                            if(!permissions.equals("display"))temporaryClients.display(info.getJSONObject("activity"),false);
                            details.setText((permissions.equals("display")?"TV connected · ":"Computer connected · ")+info.getInt("requests")+" requests"
                                +(last==0?"":"\nLast access · "+Latest.when(HostActivity.this,last))
                                +"\nSharing · "+AssistantAccessDialog.names(permissions));
                        }catch(Exception e){stopSharing();return;}
                    }
                    main.postDelayed(this,2000);
                });
            });
        }
    };
    private final Runnable checkWifi=new Runnable(){
        public void run(){
            if(network==null)return;
            var cm=getSystemService(ConnectivityManager.class);
            if(!network.equals(cm.getActiveNetwork())||!address.equals(wifi(cm,network))){
                stopSharing();
                return;
            }
            main.postDelayed(this,1000);
        }
    };
    private final Runnable expire=this::stopSharing;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui=new NightUi(this);
        var root=ui.stack(false);
        ui.insets(root);
        setContentView(root);
        var scroller=new ScrollView(this);
        scroller.setVerticalScrollBarEnabled(false);
        panel=ui.stack(false);
        ui.pad(panel,20,10);
        scroller.addView(panel);
        barSlot=ui.stack(false);root.addView(barSlot,ui.full(0));
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        status=ui.note(root,"Opening local history…",8);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(status,20,4);
        root.addView(scroller,new LinearLayout.LayoutParams(-1,0,1));
        boolean dashboard=getIntent().getBooleanExtra("dashboard",false);
        if(!dashboard){
            status.setVisibility(View.GONE);
            settings(getIntent().getStringExtra("settingsPage"));
            return;
        }
        String section=getIntent().getStringExtra("section");
        String title=switch(section==null?"":section){
            case "history" -> "Workout history";
            case "strength" -> "Strength training";
            case "routes" -> "Routes";
            case "tv" -> "Live workout display";
            default -> "Dashboard";
        };
        title(title);
        loading=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        loading.setIndeterminate(true);
        root.addView(loading,2,ui.full(0));
        loading.setVisibility("tv".equals(section)?View.GONE:View.VISIBLE);
        // Opening again also restarts the local page server, which a plain reload would not.
        retry=ui.button("Retry",R.drawable.ic_refresh,true);
        retry.setOnClickListener(v->recreate());
        retry.setVisibility(View.GONE);
        var retryPlace=ui.full(12);retryPlace.leftMargin=retryPlace.rightMargin=ui.dp(20);
        root.addView(retry,3,retryPlace);
        worker.execute(()->{
            try{
                String result=PhoneHost.call(this,"dashboard",section==null?"":section);
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    if("tv".equals(section))chooseDisplay(root,result);
                    else show(root,result);
                });
            }catch(Exception failure){
                runOnUiThread(()->{if(!isDestroyed())failedToLoad("Couldn’t open your history");});
            }
        });
    }
    private void title(String text){title(text,null);}
    private void title(String text,View trailing){
        barSlot.removeAllViews();ui.topBar(barSlot,text,trailing,this::back);
    }
    /** Back walks through the pages you opened inside the Dashboard before leaving it. */
    private void back(){
        if(browser!=null&&retry.getVisibility()!=View.VISIBLE&&browser.canGoBack())browser.goBack();else finish();
    }
    // Only pre-33 Android dispatches this fallback. Newer devices use the callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){back();}
    private TextView retry;
    private void failedToLoad(String text){
        loading.setVisibility(View.GONE);
        if(browser!=null)browser.setVisibility(View.GONE);
        message(text);
        retry.setVisibility(View.VISIBLE);
    }
    private static final java.util.Set<String> VIEWS=java.util.Set.of("overview","timeline","trends","quality","archive",
        "meals","composition","phone","ecg","journal","devices");
    private void message(String text){
        status.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
        status.setText(text);
    }
    private void openPage(String page){
        startActivity(new Intent(this,HostActivity.class).putExtra("settingsPage",page));
    }
    private void settings(String page){
        switch(page==null?"":page){
            case "watch" -> watchControls();
            case "backups" -> transferControls();
            case "computer" -> desktopControls();
            case "copies" -> copyControls();
            case "sharing" -> sharingControls(false);
            case "clients" -> sharingControls(true);
            case "extras" -> extraControls();
            default -> overview();
        }
    }
    private void overview(){
        title("Phone server");
        var summary=ui.group(panel,16);
        summary.setBackground(ui.round(NightUi.TINT,18,NightUi.LINE,Math.max(1,ui.dp(1))));
        location=ui.row(summary,R.drawable.ic_phone,NightUi.ACCENT,"Phone only","Your history is saved on this phone.",null);
        var options=ui.group(panel,18);
        watchRow=ui.row(options,R.drawable.ic_watch,NightUi.ACCENT,"Watch","Pair or receive recordings",v->openPage("watch"));
        backupRow=ui.row(options,R.drawable.ic_shield,NightUi.ACCENT,"Backups","Save or restore your history",v->openPage("backups"));
        computerRow=ui.row(options,R.drawable.ic_laptop,NightUi.ACCENT,"Computer","Optional",v->openPage("computer"));
        ui.row(options,R.drawable.ic_link,NightUi.ACCENT,"Sharing","Google TV or an AI assistant",v->openPage("sharing"));
        ui.row(options,R.drawable.ic_list,NightUi.ACCENT,"AI clients","Connections, recent requests and permissions",v->openPage("clients"));
        ui.row(options,R.drawable.ic_sliders,NightUi.ACCENT,"Training and imports","Units, joint preferences and O2Ring",v->openPage("extras"));
        storage=ui.note(panel,"",14);
    }
    private void refreshOverview(){
        boolean linked=DesktopJob.paired(this),copies=HomeDevices.paired(this);
        ui.set(location.name,linked?"Computer linked":copies?"Desktop copies on":"Phone only");
        location.subtitle(linked?"Your phone keeps the main history.":copies?"Your phone keeps the originals.":"Your history is saved on this phone.");
        computerRow.subtitle(linked?"Manage computer link":copies?"Manage copies sent to your computer":"Optional backups and workout sync");
        long last=getSharedPreferences("backups",0).getLong("verified",0);
        backupRow.subtitle(last==0?"Save or restore your history":"Last checked "+Latest.when(this,last));
        worker.execute(()->{
            try{
                long mb=Long.parseLong(PhoneHost.call(this,"storage_status"));
                runOnUiThread(()->{
                    storage.setTextColor(mb<512?NightUi.WARN:NightUi.SOFT);
                    storage.setText(mb<512?"Low storage · Free at least 512 MB for audio replay."
                        :android.text.format.Formatter.formatShortFileSize(this,mb*1024*1024)+" free on this phone");
                });
            }catch(Exception failure){runOnUiThread(()->storage.setText("Storage check unavailable."));}
        });
    }
    private void sharingControls(boolean clientsFirst){
        manage=ui.overflow("Trusted Mac",menu->{
            if(editAction!=null)menu.add("Edit permissions","What this Mac’s assistants can read",editAction);
            if(eventAction!=null)menu.add("Add event reports","",eventAction);
            menu.add("Revoke Mac","All its assistants lose access",this::revoke);
        });
        manage.setVisibility(View.GONE);
        title(clientsFirst?"AI clients":"Sharing",manage);
        if(!clientsFirst)ui.note(panel,"Pairing needs private Wi-Fi. Temporary sharing ends when you leave this page.",10);
        shareOptions=ui.group(panel,18);
        if(!clientsFirst)ui.row(shareOptions,R.drawable.ic_laptop,NightUi.ACCENT,"AI clients","See which assistants are connected",v->openPage("clients"));
        ui.row(shareOptions,R.drawable.ic_health,NightUi.ACCENT,"Google TV","Show a live workout for up to 3 hours",v->{
            new AlertDialog.Builder(this).setTitle("Share your workout screen?")
                .setMessage("Anyone near the TV can see your live metrics, last workout and coach messages. Ends after three hours or when you leave.")
                .setNegativeButton("Cancel",null).setPositiveButton("Pair TV",(dialog,i)->share("display")).show();
        });
        ui.row(shareOptions,R.drawable.ic_list,NightUi.ACCENT,"AI assistant","Choose what to share for 15 minutes",
            v->new AssistantAccessDialog(ui,false,this::share).show());
        ui.note(shareOptions,"Your computer’s assistant may send selected data to its cloud provider.",0).setPadding(ui.dp(16),0,ui.dp(16),ui.dp(16));
        trustPanel=ui.stack(false);
        panel.addView(trustPanel,ui.full(clientsFirst?0:10));
        if(clientsFirst){
            shareOptions.setVisibility(View.GONE);
            clients=new AssistantClients(ui,trustPanel);
        }
        trustInfo=ui.note(trustPanel,"Checking trusted access…",4);
        pairMac=ui.button("Trust a Mac",true);
        pairMac.setOnClickListener(v->new AssistantAccessDialog(ui,true,this::share).show());
        manageMac=ui.button("Pause access",false);
        manageMac.setOnClickListener(v->{
            if(TrustedAssistant.running){
                ResumeConnections.forget(this,TrustedAssistant.class);
                stopService(new Intent(this,TrustedAssistant.class));
            }else{
                var cm=getSystemService(ConnectivityManager.class);
                startTrusted(wifi(cm,cm.getActiveNetwork()));
            }
        });
        for(var button:new TextView[]{pairMac,manageMac}){
            trustPanel.addView(button,ui.full(10));
            button.setVisibility(View.GONE);
        }
        if(clientsFirst){
            ui.note(trustPanel,"All clients on this Mac share these permissions.",12);
            var sessions=ui.button("Temporary sharing",false);
            sessions.setOnClickListener(v->openPage("sharing"));
            trustPanel.addView(sessions,ui.full(8));
        }
        access=ui.stopButton("Stop sharing",true);
        panel.addView(access,ui.full(14));
        access.setVisibility(View.GONE);
        access.setOnClickListener(v->stopSharing());
        pairingCode=new ImageView(this);
        pairingCode.setContentDescription("Private pairing code for BodyReadout on your Mac");
        pairingCode.setVisibility(View.GONE);
        var layout=ui.full(14);
        layout.height=ui.dp(220);
        panel.addView(pairingCode,layout);
        details=ui.live(panel,12);
        temporaryClients=new AssistantClients(ui,panel);
    }

    private LinearLayout trustPanel;
    private TextView trustInfo,pairMac,manageMac;
    private ImageView manage;
    private Runnable editAction,eventAction;
    private void revoke(){
        new AlertDialog.Builder(this).setTitle("Revoke this Mac?")
            .setMessage("All its assistants lose access. You’ll need a new code to pair again.")
            .setNegativeButton("Cancel",null).setPositiveButton("Revoke",(d,i)->{
                ResumeConnections.forget(this,TrustedAssistant.class);
                stopService(new Intent(this,TrustedAssistant.class));
                worker.execute(()->{
                    try{PhoneHost.call(this,"revoke_trusted");}
                    catch(Exception error){runOnUiThread(()->message("Could not revoke access. Try again."));}
                });
            }).show();
    }
    private void confirmEvents(String revision,String labels){
        new AlertDialog.Builder(this).setTitle("Add event reports?")
            .setMessage("All assistants enabled on this Mac will be able to read the following reports from your selected sources.\n\n"+labels)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Add reports",(d,i)->worker.execute(()->{
                try{
                    PhoneHost.call(this,"enable_event_reports",revision);
                    runOnUiThread(()->{
                        if(!visible)return;
                        message("Event reports added. Reconnect your assistant to use them.");
                        refreshTrust.run();
                    });
                }catch(Exception failure){
                    runOnUiThread(()->message("Reopen Sharing and try again."));
                }
            })).show();
    }
    private void editPermissions(String revision,java.util.Set<String> selected){
        new AssistantAccessDialog(ui,true,selected,groups->{
            var actions=new java.util.ArrayList<String>();
            for(String key:groups.split(","))if(AssistantAccessDialog.sensitive(key))actions.add(key);
            worker.execute(()->{
                try{
                    PhoneHost.call(this,"update_trusted",revision,groups,String.join(",",actions));
                    runOnUiThread(()->{
                        if(!visible)return;
                        message("Saved. Reconnect your assistant to use the new permissions.");
                        refreshTrust.run();
                    });
                }catch(Exception error){
                    runOnUiThread(()->message("Could not save permissions. Reopen Sharing and try again."));
                }
            });
        }).show();
    }
    private boolean radioAsked;
    private void startTrusted(String ip){
        if(!AssistantRadio.permitted(this)&&!radioAsked){
            radioAsked=true;
            requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_ADVERTISE,
                android.Manifest.permission.BLUETOOTH_CONNECT},855);
            return;
        }
        if(ip==null&&!AssistantRadio.permitted(this)){
            message("Allow Nearby devices or connect to private Wi-Fi.");return;
        }
        try{
            startForegroundService(new Intent(this,TrustedAssistant.class).putExtra("address",ip));
            message("");
        }catch(RuntimeException e){
            worker.execute(()->PhoneHost.call(this,"pause_trusted"));
            message("Access paused. Reopen Sharing and tap Resume access.");
        }
    }
    private final Runnable refreshTrust=new Runnable(){
        public void run(){
            if(!visible||trustPanel==null)return;
            worker.execute(()->{
                String value;
                try{value=PhoneHost.call(HostActivity.this,"trusted_status");}
                catch(Exception e){value="error";}
                String result=value;
                runOnUiThread(()->{
                    if(!visible)return;
                    boolean paired=!result.isEmpty(),on=TrustedAssistant.running;
                    pairMac.setVisibility(paired?View.GONE:View.VISIBLE);
                    manageMac.setVisibility(paired?View.VISIBLE:View.GONE);
                    manage.setVisibility(paired?View.VISIBLE:View.GONE);
                    ui.set(manageMac,on?"Pause access":"Resume access");
                    editAction=eventAction=null;
                    String text="No trusted Mac";
                    if(clients!=null&&!paired)clients.hide();
                    if(clients!=null&&!paired)text="No trusted Mac";
                    if(paired)try{
                        var info=new JSONObject(result);
                        String endpoint=info.getString("endpoint");
                        String state=!on?"Paused":TrustedAssistant.bluetoothReady()
                            ?(endpoint.isEmpty()?"Bluetooth":"Bluetooth first · Wi-Fi "+endpoint)
                            :(endpoint.isEmpty()?"Waiting for Bluetooth or Wi-Fi":"Wi-Fi "+endpoint);
                        if(clients!=null)clients.display(info.getJSONObject("activity"),!on||endpoint.isEmpty());
                        long last=info.getLong("last");
                        var list=info.getJSONArray("groups");
                        var selected=new java.util.HashSet<String>();
                        for(int i=0;i<list.length();i++)selected.add(list.getString(i));
                        String revision=info.getString("revision");
                        editAction=()->editPermissions(revision,selected);
                        var reports=info.getJSONArray("event_reports");
                        if(reports.length()>0){
                            var labels=new StringBuilder();
                            for(int i=0;i<reports.length();i++)labels.append("• ").append(reports.getString(i)).append("\n");
                            eventAction=()->confirmEvents(revision,labels.toString());
                        }
                        String actions=selected.contains("meal_agent")?"\nMeal analysis allowed":"";
                        if(selected.contains("coach"))actions+="\nWorkout messages allowed";
                        text="Trusted Mac · "+state+"\n"+selected.size()+" permissions"+(actions.isEmpty()?" · Read only":actions)
                            +(last==0?"":"\nLast access · "+Latest.when(HostActivity.this,last));
                    }catch(Exception e){
                        if(clients!=null)clients.hide();
                        text="Unable to check Mac access.";
                    }
                    ui.set(trustInfo,text);
                    main.removeCallbacks(this);
                    main.postDelayed(this,1500);
                });
            });
        }
    };

    private static android.graphics.Bitmap invitation(JSONObject info) throws Exception {
        String text="bodyreadout-mcp-v1\n"+info.getString("endpoint")+"\n"
            +info.getString("fingerprint")+"\n"+info.getString("code");
        int size=512;
        var matrix=new com.google.zxing.qrcode.QRCodeWriter().encode(text,com.google.zxing.BarcodeFormat.QR_CODE,size,size);
        int[] pixels=new int[size*size];
        for(int y=0;y<size;y++)for(int x=0;x<size;x++)
            pixels[y*size+x]=matrix.get(x,y)?0xff000000:0xffffffff;
        return android.graphics.Bitmap.createBitmap(pixels,size,size,android.graphics.Bitmap.Config.RGB_565);
    }

    private void hidePairingCode(){
        pairingCode.setImageDrawable(null);
        pairingCode.setVisibility(View.GONE);
    }

    private static final int PAIR_DESKTOP=404;
    private void desktopControls(){
        title("Computer");
        ui.note(panel,"Optional. Your history stays on this phone.",10);
        var choices=ui.group(panel,18);
        boolean linked=DesktopJob.paired(this),copies=HomeDevices.paired(this);
        if(!copies||linked){
            ui.row(choices,R.drawable.ic_laptop,NightUi.ACCENT,linked?"Manage computer link":"Link a computer",
                "Receive home workouts and back up your phone",v->startActivityForResult(new Intent(this,DesktopActivity.class),409));
        }
        if(!linked){
            ui.row(choices,R.drawable.ic_refresh,NightUi.ACCENT,copies?"Manage desktop copies":"Send copies to a computer",
                "Copy new readings and gym workouts over Wi-Fi",v->startActivityForResult(new Intent(this,HostActivity.class).putExtra("settingsPage","copies"),408));
        }
        if(!linked&&!copies){
            ui.row(choices,R.drawable.ic_info,NightUi.ACCENT,"After a transfer",
                "Which devices need to reconnect?",v->PhoneHost.afterTransfer(ui,null));
        }
    }
    private void copyControls(){
        boolean linked=HomeDevices.paired(this);
        title("Desktop copies");
        ui.note(panel,"Sends new blood sugar, blood pressure, weight and gym workouts.",10);
        if(linked){
            showCopies();
            var retry=ui.button("Retry desktop copies",false);
            panel.addView(retry,ui.full(8));
            retry.setOnClickListener(v->{Mirror.retry(this);main.postDelayed(this::showCopies,2500);});
        }
        var link=ui.button(linked?"Disconnect desktop":"Scan desktop pairing code",!linked);
        panel.addView(link,ui.full(8));
        link.setOnClickListener(v->{
            if(!linked){startActivityForResult(new Intent(this,PairScan.class),PAIR_DESKTOP);return;}
            new AlertDialog.Builder(this).setTitle("Stop desktop copies?")
                .setMessage("Any transfer in progress will finish. Cancel remaining copies and keep the originals here. Existing history on the computer and its equipment assignments stay there.")
                .setNegativeButton("Cancel",null).setPositiveButton("Disconnect",(d,i)->{
                    link.setEnabled(false);
                    message("Finishing the current transfer…");
                    Mirror.detach(this,ok->runOnUiThread(()->{
                        if(ok)recreate();
                        else{link.setEnabled(true);message("Unable to disconnect. Check storage and retry.");}
                    }));
                }).show();
        });
    }
    private void showCopies(){
        long last=Push.peer(this).getLong("synced",0);
        int count=Mirror.pending(this).length;
        message((count==0?"Up to date":count+" pending")+" · "+(last==0?"No copies yet":"Last copy "+Latest.when(this,last)));
    }
    private void authorize(String descriptor){
        var code=password("8-digit code");
        code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Enable desktop copies?")
            .setMessage("Future glucose, pressure, weight and gym records will be shared with this computer over Wi-Fi. The computer can also request device setup with confirmation.")
            .setView(code).setNegativeButton("Cancel",null).setPositiveButton("Pair",(d,i)->{
                String pin=code.getText().toString();code.setText("");
                if(!pin.matches("[0-9]{8}")){message("Scan again and enter eight digits.");return;}
                worker.execute(()->{
                    try{Push.pair(this,pin,descriptor);runOnUiThread(this::recreate);}
                    catch(Exception e){runOnUiThread(()->message("Could not pair. Check the code and Wi-Fi."));}
                });
            }).show();
    }

    private static final int PAIR_WATCH=403;
    private TextView receiver,watchHelp,pairWatch,revokeWatch;
    private boolean checkedWatchAccess;
    private final Runnable updateReceiver=new Runnable(){
        public void run(){
            if(!visible||(receiver==null&&watchRow==null))return;
            String ip=WatchReceiver.address;
            boolean live=WatchReceiver.connected(), enabled=WatchReceiver.enabled();
            if(watchRow!=null)watchRow.subtitle(live?"Watch connected":!enabled?"Off":WatchReceiver.bluetoothReady()?"On":ip==null?"Waiting for connection":"On");
            if(receiver!=null){
                ui.set(receiver,!enabled?"Receive watch data":"Stop receiving");
                boolean radio=WatchReceiver.bluetoothReady();
                ui.set(watchHelp,live?"Watch connected"
                    :!enabled?"Off. To pair a new watch, put both devices on the same Wi-Fi first."
                    :!radio&&ip==null?"Turn on Bluetooth and allow Nearby devices."
                    :ip==null?"Ready for your paired watch. To pair a new one, join Wi-Fi and turn this off and on."
                    :"On the watch, tap Pair phone, or Mac paired → Switch to phone. Then scan its code here.");
                pairWatch.setVisibility(ip==null||live?View.GONE:View.VISIBLE);
                if(enabled){
                    checkedWatchAccess=false;
                    revokeWatch.setVisibility(View.GONE);
                }else if(!checkedWatchAccess){
                    checkedWatchAccess=true;
                    boolean hasAccess=new java.io.File(getNoBackupFilesDir(),"history/health/watch.token").isFile();
                    revokeWatch.setVisibility(hasAccess?View.VISIBLE:View.GONE);
                }
            }
            main.postDelayed(this,1000);
        }
    };
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==854&&!isFinishing())startReceiver();
        if(code==855&&!isFinishing()&&trustPanel!=null){
            var cm=getSystemService(ConnectivityManager.class);
            startTrusted(wifi(cm,cm.getActiveNetwork()));
        }
    }
    private void startReceiver(){
        var cm=getSystemService(ConnectivityManager.class);
        if(!WatchBluetooth.permitted(this)&&wifi(cm,cm.getActiveNetwork())==null){
            message("Allow Nearby devices or connect to private Wi-Fi.");return;
        }
        try{startForegroundService(new Intent(this,WatchReceiver.class));}
        catch(RuntimeException e){message("Unable to start the receiver.");}
    }
    private void watchControls(){
        title("Watch");
        watchHelp=ui.note(panel,"",12);
        receiver=ui.button("Receive watch data",true);panel.addView(receiver,ui.full(10));
        receiver.setOnClickListener(v->{
            message("");
            Intent intent=new Intent(this,WatchReceiver.class);
            if(WatchReceiver.enabled()){
                ResumeConnections.forget(this,WatchReceiver.class);
                stopService(intent);
                return;
            }
            if(!WatchBluetooth.permitted(this)){
                requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT},854);
                return;
            }
            startReceiver();
        });
        pairWatch=ui.button("Scan watch code",false);panel.addView(pairWatch,ui.full(8));
        pairWatch.setOnClickListener(v->{
            if(WatchReceiver.address==null){message("Start the watch receiver first.");return;}
            startActivityForResult(new Intent(this,PairScan.class).putExtra("watch",true),PAIR_WATCH);
        });
        revokeWatch=ui.button("Disconnect all watches",false);panel.addView(revokeWatch,ui.full(18));
        revokeWatch.setOnClickListener(v->new AlertDialog.Builder(this)
            .setTitle("Disconnect all watches?")
            .setMessage("Finish pending transfers and stop the receiver first. Saved history stays on this phone. Watches will need to pair again.")
            .setNegativeButton("Cancel",null).setPositiveButton("Disconnect",(dialog,which)->worker.execute(()->{
                try{
                    PhoneHost.call(this,"revoke_watch");
                    getSharedPreferences("watch-status",0).edit().putLong("last",0).apply();
                    runOnUiThread(()->{revokeWatch.setVisibility(View.GONE);message("Watch access revoked.");});
                }catch(Exception e){
                    runOnUiThread(()->message("Stop the watch receiver and try again."));
                }
            })).show());
    }
    private void sendWatch(String invitation){
        new AlertDialog.Builder(this).setTitle("Allow this watch to send recordings?")
            .setNegativeButton("Cancel",null).setPositiveButton("Allow",(d,i)->worker.execute(()->{
                try{
                    String ip=WatchReceiver.address;
                    if(ip==null)throw new IllegalStateException();
                    String packet=dev.loor.brand.WatchInvitation.seal(invitation,PhoneHost.call(this,"watch_link",ip));
                    var command=new Intent(Intent.ACTION_VIEW,Uri.parse("workoutpulse://pair-v1/"+packet)).addCategory(Intent.CATEGORY_BROWSABLE);
                    new androidx.wear.remote.interactions.RemoteActivityHelper(this,getMainExecutor())
                        .startRemoteActivity(command,null).get(10,TimeUnit.SECONDS);
                    runOnUiThread(()->message("Confirm on the watch to finish pairing."));
                }catch(Exception e){runOnUiThread(()->message("Watch unavailable. Open a fresh code and try again."));}
            })).show();
    }

    private static final int RING=407;
    private void extraControls(){
        title("Training and imports");
        var options=ui.button("Units and joints to spare",false);
        panel.addView(options,ui.full(8));
        options.setOnClickListener(v->worker.execute(()->{
            try{
                var info=new JSONObject(PhoneHost.call(this,"preferences"));
                boolean[] selection=new boolean[6];
                selection[0]=info.getString("units").equals("km");
                String[] names={"kilometers","elbow","wrist","shoulder","knee","back"};
                var excluded=info.getJSONArray("avoid");
                for(int i=0;i<excluded.length();i++)
                    for(int k=1;k<names.length;k++)if(names[k].equals(excluded.getString(i)))selection[k]=true;
                runOnUiThread(()->new AlertDialog.Builder(this).setTitle("Training preferences")
                    .setMultiChoiceItems(new String[]{"Show kilometers instead of miles","Spare elbows","Spare wrists","Spare shoulders","Spare knees","Spare back"},
                        selection,(dialog,k,checked)->selection[k]=checked)
                    .setNegativeButton("Cancel",null).setPositiveButton("Save",(dialog,which)->{
                        var values=new org.json.JSONArray();
                        for(int k=1;k<names.length;k++)if(selection[k])values.put(names[k]);
                        worker.execute(()->{
                            try{
                                PhoneHost.call(this,"set_preferences",selection[0]?"km":"mi",values.toString());
                                GymStore.units(this,!selection[0]);
                                runOnUiThread(()->message("Training preferences saved."));
                            }catch(Exception failure){runOnUiThread(()->message("Could not save preferences."));}
                        });
                    }).show());
            }catch(Exception failure){runOnUiThread(()->message("Could not open training preferences."));}
        }));
        ui.heading(panel,"Oxygen recordings",false);
        var ring=ui.button("Import O2Ring-S file",false);
        panel.addView(ring,ui.full(8));
        ui.note(panel,"Experimental. Choose the original .bin file.",8);
        ring.setOnClickListener(v->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),RING));
    }
    private void ringFile(Uri uri){
        message("Checking ring recording…");
        worker.execute(()->{
            var resolver=getContentResolver();
            try(var cursor=resolver.query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null);
                var file=resolver.openFileDescriptor(uri,"r")){
                if(file==null||cursor==null||!cursor.moveToFirst())throw new java.io.IOException();
                String seconds=PhoneHost.call(this,"import_ring",Integer.toString(file.getFd()),cursor.getString(0));
                runOnUiThread(()->message("Ring recording imported · "+seconds+" seconds."));
            }catch(Exception failure){
                runOnUiThread(()->message("No change. Check the original filename, file contents and storage."));
            }
        });
    }
    private static final int SAVE=401,RESTORE=402,VERIFY=405,MERGE=406;
    private TextView verification;
    private void transferControls(){
        title("Backups");
        ui.note(panel,"Encrypted with a passphrase. Device pairings aren’t included.",10);
        var save=ui.button("Create encrypted backup",true);
        panel.addView(save,ui.full(16));
        save.setOnClickListener(v->select(SAVE));
        long last=getSharedPreferences("backups",0).getLong("verified",0);
        verification=ui.note(panel,last==0?"No backup checked yet.":"Last checked "+Latest.when(this,last),10);
        var actions=ui.group(panel,16);
        ui.row(actions,R.drawable.ic_checked,NightUi.ACCENT,"Check a backup","Test a file without changing your history",v->select(VERIFY));
        ui.row(actions,R.drawable.ic_refresh,NightUi.ACCENT,"Restore history","For an empty phone, before pairing devices",v->select(RESTORE));
        ui.row(actions,R.drawable.ic_laptop,NightUi.ACCENT,"Apply merged history","Use a file that combines phone and computer edits",v->select(MERGE));
    }
    private void select(int action){
        stopSharing();
        if(action==MERGE&&Mirror.pending(this).length>0){
            message("Finish desktop copies first.");return;
        }
        if(action==RESTORE&&HomeDevices.paired(this)){message("Restore before desktop pairing.");return;}
        var queued=Push.out(this).listFiles((d,name)->name.endsWith(".json"));
        if(action!=VERIFY&&(WatchReceiver.enabled()||Listen.running||GymService.active||PressureSync.waiting(this)>0
                ||queued==null||queued.length>0)){
            message("Stop receivers and recording, then retry pending imports.");return;
        }
        Intent picker=new Intent(action==SAVE?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream");
        if(action==SAVE)picker.putExtra(Intent.EXTRA_TITLE,"BodyReadout.brh");
        startActivityForResult(picker,action);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==410){
            if(result==RESULT_OK && data!=null && browser!=null){
                String key=data.getStringExtra("key");
                int reps=data.getIntExtra("reps",0);
                if(key!=null && reps>0 && reps<=600)
                    browser.evaluateJavascript("window.formEstimate?.("+JSONObject.quote(key)+","+reps+")",null);
            }
            return;
        }
        if(request==408){recreate();return;}
        if(request==409){if(PhoneHost.paused(this))finish();else recreate();return;}
        if(result==RESULT_OK&&request==RING&&data!=null&&data.getData()!=null){ringFile(data.getData());return;}
        if(result==RESULT_OK&&request==PAIR_DESKTOP&&data!=null){
            authorize(data.getStringExtra("receiver"));return;
        }
        if(result==RESULT_OK&&request==PAIR_WATCH&&data!=null){
            sendWatch(data.getStringExtra("receiver"));return;
        }
        if(result!=RESULT_OK||data==null||data.getData()==null||(request!=SAVE&&request!=RESTORE&&request!=VERIFY&&request!=MERGE))return;
        var uri=data.getData();
        boolean save=request==SAVE,verify=request==VERIFY,merge=request==MERGE;
        var box=ui.stack(false);ui.pad(box,22,10);
        var first=password("Passphrase · 12 or more characters");box.addView(first);
        var second=password("Repeat passphrase");if(save)box.addView(second);
        var dialog=new AlertDialog.Builder(this).setTitle(save?"Protect your history":verify?"Verify a backup":merge?"Apply merged history?":"Restore your history")
            .setMessage(save?"Keep the passphrase separately. It cannot be reset.":verify?"Test a full restore in temporary storage. Your history stays unchanged.":merge?"Applies edits and removals from the merged file. Keep both original backups.":"Only open a backup you created. No existing history will be replaced.")
            .setView(box).setPositiveButton(save?"Export":verify?"Verify":merge?"Apply":"Restore",null).setNegativeButton("Cancel",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String pass=first.getText().toString();
            if(pass.length()<12||save&&!pass.contentEquals(second.getText())){
                first.setError("Check the passphrase and length.");return;
            }
            first.setText("");second.setText("");dialog.dismiss();
            message(save?"Encrypting history…":"Verifying backup…");
            worker.execute(()->{
                try(var file=getContentResolver().openFileDescriptor(uri,save?"wt":"r")){
                    if(file==null)throw new java.io.IOException();
                    String count=PhoneHost.call(this,save?"backup":verify?"verify":merge?"reconcile":"recover",Integer.toString(file.getFd()),pass);
                    if(verify){
                        getSharedPreferences("backups",0).edit().putLong("verified",System.currentTimeMillis()).apply();
                        runOnUiThread(()->verification.setText("Verified now · "+count+" history files. Active history unchanged."));
                    }else{
                        if(!save){
                            getSharedPreferences("latest",0).edit().clear().commit();
                            Latest.accept(this,PhoneHost.call(this,"latest"));
                        }
                        runOnUiThread(()->message((save?"Exported ":merge?"Merged ":"Restored ")+count+" history files."));
                    }
                }catch(Exception failure){
                    runOnUiThread(()->message(save?"Backup incomplete. Finish workouts and check available space.":verify?"Verification failed. Check the backup, passphrase and space.":merge?"Could not merge. Finish transfers, check the passphrase and use a fresh export.":"Restore failed. Check the passphrase, backup and empty destination."));
                }
            });
        });
    }
    private EditText password(String hint){
        var field=new EditText(this);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        field.setHint(hint);return field;
    }
    private TextView details;
    static String wifi(ConnectivityManager cm,Network net){
        var caps=cm.getNetworkCapabilities(net);
        var links=cm.getLinkProperties(net);
        if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||links==null)return null;
        for(var link:links.getLinkAddresses()){
            var ip=link.getAddress();
            if(ip instanceof Inet4Address&&ip.isSiteLocalAddress())return ip.getHostAddress();
        }
        return null;
    }
    private void share(String groups){
        var cm=getSystemService(ConnectivityManager.class);
        var current=cm.getActiveNetwork();
        String ip=wifi(cm,current);
        if(ip==null){details.setText("Connect to private Wi-Fi to share.");return;}
        int id=++session;
        permissions=groups;
        network=current;
        address=ip;
        shareOptions.setVisibility(View.GONE);
        trustPanel.setVisibility(View.GONE);
        access.setVisibility(View.VISIBLE);
        details.setText("Starting…");
        main.post(checkWifi);
        boolean screen=groups.equals("display");
        if(screen)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        main.postDelayed(expire,screen?10800000:900000);
        worker.execute(()->{
            try{
                var info=new JSONObject(PhoneHost.call(this,"open_mcp",ip,groups));
                String caption=(screen?"On the TV, enter the address. Check that the fingerprints match, then enter the code.\n\n":
                    "On your Mac, open BodyReadout → AI Assistants and scan this code within two minutes.\n\n")
                    +info.getString("endpoint")+"\nFingerprint\n"+info.getString("fingerprint")+"\nOne-time code  "+info.getString("code")
                    +"\n\nSharing · "+AssistantAccessDialog.names(groups);
                var image=screen?null:invitation(info);
                runOnUiThread(()->{
                    if(session!=id||!visible)return;
                    if(image!=null){
                        pairingCode.setImageBitmap(image);
                        pairingCode.setVisibility(View.VISIBLE);
                    }
                    details.setText(caption);
                    main.post(activityCheck);
                });
            }catch(Exception e){
                runOnUiThread(()->{if(session==id){stopSharing();details.setText("Could not open a private session.");}});
            }
        });
    }
    private void stopSharing(){
        if(network==null)return;
        network=null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        session++;
        main.removeCallbacks(checkWifi);
        main.removeCallbacks(activityCheck);
        main.removeCallbacks(expire);
        hidePairingCode();
        details.setText("");
        temporaryClients.hide();
        shareOptions.setVisibility(clients==null?View.VISIBLE:View.GONE);
        trustPanel.setVisibility(View.VISIBLE);
        access.setVisibility(View.GONE);
        worker.execute(()->PhoneHost.call(this,"close_mcp"));
    }
    @Override protected void onStart(){
        super.onStart();
        visible=true;
        if(location!=null)refreshOverview();
        updateReceiver.run();
        refreshTrust.run();
    }
    @Override protected void onPause(){stopSharing();super.onPause();}
    @Override protected void onStop(){
        visible=false;main.removeCallbacks(updateReceiver);main.removeCallbacks(refreshTrust);
        if(display!=null)display.dismiss();
        stopSharing();
        super.onStop();
    }
    private void chooseDisplay(LinearLayout root,String url){
        message("Anyone near the screen can see your live metrics, messages and last workout.");
        var here=ui.button("Show on this phone",true);
        panel.addView(here,ui.full(12));
        here.setOnClickListener(v->{
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            show(root,url);
        });
        var manager=getSystemService(android.hardware.display.DisplayManager.class);
        var screens=manager.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if(screens.length==0)ui.note(panel,"No second display connected",8);
        for(Display screen:screens){
            var option=ui.button("Show on "+screen.getName(),false);
            panel.addView(option,ui.full(10));
            option.setOnClickListener(v->{
                if(display!=null||!screen.isValid())return;
                var target=new Presentation(this,screen);
                var view=web(target.getContext(),url);
                target.setContentView(view);
                target.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                target.setOnDismissListener(d->{view.destroy();display=null;finish();});
                try{
                    target.show();
                    display=target;
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    panel.removeAllViews();
                    title("Workout display");
                    ui.note(panel,"Showing workout on "+screen.getName()+". Leaving this screen ends the presentation.",8);
                    var stop=ui.button("Stop display",true);
                    panel.addView(stop,ui.full(12));
                    stop.setOnClickListener(button->target.dismiss());
                }catch(WindowManager.InvalidDisplayException e){
                    view.destroy();message("Display unavailable. Reconnect and try again.");
                }
            });
        }
    }
    private void show(LinearLayout root,String url){
        root.removeView((View)panel.getParent());
        message("Loading…");
        String ecg=getIntent().getStringExtra("ecgId");
        if(ecg!=null&&ecg.matches("[a-f0-9-]{36}"))url+="#ecg:"+ecg;
        String view=getIntent().getStringExtra("view");
        if(view!=null&&VIEWS.contains(view))url+="#"+view;
        browser=web(this,url);
        browser.setBackgroundColor(NightUi.BG);
        root.addView(browser,new LinearLayout.LayoutParams(-1,0,1));
    }
    private WebView web(android.content.Context context,String url){
        String base=url.substring(0,url.lastIndexOf('/')+1);
        var browser=new WebView(context);
        var settings=browser.getSettings();
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setJavaScriptEnabled(true);
        if(url.equals(base+"strength"))browser.setWebChromeClient(new WebChromeClient());
        browser.setWebViewClient(new WebViewClient(){
            private boolean failed;
            @Override public void onPageStarted(WebView v,String page,android.graphics.Bitmap favicon){
                failed=false;
                if(v==HostActivity.this.browser){loading.setVisibility(View.VISIBLE);message("Loading…");}
            }
            @Override public void onPageCommitVisible(WebView v,String page){
                if(v==HostActivity.this.browser&&!failed){loading.setVisibility(View.GONE);message("");}
            }
            @Override public void onReceivedError(WebView v,WebResourceRequest request,WebResourceError error){
                if(v==HostActivity.this.browser&&request.isForMainFrame()){
                    failed=true;
                    failedToLoad("Couldn’t open this page");
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){
                Uri target=request.getUrl();
                if(request.isForMainFrame() && request.hasGesture() && v==HostActivity.this.browser
                        && url.equals(base+"strength") && url.equals(v.getUrl())
                        && target.toString().startsWith(base+"form-check?")){
                    String exercise=target.getQueryParameter("exercise"), key=target.getQueryParameter("key");
                    if(exercise!=null && key!=null && key.matches("[0-9a-z_-]{1,120}")
                            && java.util.Set.of("chair_squat","goblet_squat","split_squat","press","glute_bridge").contains(exercise)){
                        startActivityForResult(new Intent(HostActivity.this,FormActivity.class)
                            .putExtra("exercise",exercise).putExtra("key",key),410);
                    }
                    return true;
                }
                return !target.toString().startsWith(base);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                return request.getUrl().toString().startsWith(base)?null:
                    new WebResourceResponse("text/plain","UTF-8",null);
            }
        });
        browser.loadUrl(url);
        return browser;
    }
    @Override protected void onDestroy(){
        if(browser!=null)browser.destroy();
        if(getIntent().getBooleanExtra("dashboard",false))worker.execute(()->PhoneHost.call(this,"close_dashboard"));
        super.onDestroy();
    }
}
