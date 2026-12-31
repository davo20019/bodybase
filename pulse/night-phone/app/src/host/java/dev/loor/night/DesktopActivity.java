package dev.loor.night;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import static dev.loor.night.NightUi.*;

/** Guided, explicit cutover. Ordinary desktop copies and this link use independent grants. */
public final class DesktopActivity extends Activity {
    private static final int SCAN=33;
    private NightUi ui;
    private LinearLayout panel,barSlot;
    private ImageView more;
    /** The part of a working link that is open, or null for the summary. */
    private String part,mode="";
    private TextView status,statusBadge;
    private boolean busy;
    private HistoryImport historyImport;
    private AlertDialog progressDialog;
    private TextView step,amount;
    private ProgressBar bar;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui=new NightUi(this);
        var root=ui.stack(false);ui.insets(root);setContentView(root);
        if(state!=null)part=state.getString("part");
        barSlot=ui.stack(false);root.addView(barSlot,ui.full(0));
        bar("Computer link");ui.styleBadge(statusBadge,"Checking",SOFT);
        if(android.os.Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        var scroller=new ScrollView(this);scroller.setVerticalScrollBarEnabled(false);
        panel=ui.stack(false);ui.pad(panel,20,10);scroller.addView(panel);
        root.addView(scroller,new LinearLayout.LayoutParams(-1,0,1));
        var initCard=ui.group(panel,4);ui.pad(initCard,16,14);
        status=ui.note(initCard,"Checking setup…",0);
        status.setTextColor(INK);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        historyImport=(HistoryImport)getLastNonConfigurationInstance();
        if(historyImport!=null)return;
        if(state==null&&getIntent().getBooleanExtra("requestMove",false)&&canRequestMove())
            requestMove();
        else task("Opening settings…",()->"");
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putString("part",part);super.onSaveInstanceState(out);}
    private void bar(String title){
        barSlot.removeAllViews();
        statusBadge=ui.badge("",SOFT);
        more=ui.overflow("Computer link",menu->menu.add("Disconnect computer","History stays on this phone.",()->{if(!busy)disconnect();}));
        more.setVisibility(View.GONE);
        ui.topBar(barSlot,title,ui.beside(statusBadge,more),this::back);
    }
    private void open(String next){part=next;render(mode,status.getText().toString());}
    private void back(){if(part!=null&&!mode.isEmpty())open(null);else finish();}
    // Only pre-33 Android dispatches this fallback. Newer devices use the callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){back();}
    private boolean canRequestMove(){
        return !PhoneHost.LOCAL&&!DesktopJob.paired(this)&&HomeDevices.paired(this);
    }
    private void requestMove(){
        task("Asking your Mac to open the transfer window…",()->{
            if(!canRequestMove())return "";
            try{
                Push.connected(this,(socket,out)->{
                    out.write("{\"setup\":\"move-history\"}\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    out.flush();
                    if(socket.getInputStream().read()!=2)throw new IOException();
                });
                return "Continue on your Mac · Look for BodyReadout Transfer";
            }catch(Exception unavailable){
                return "Couldn’t reach your Mac. Wake it and check that both devices are on the same Wi-Fi.";
            }
        });
    }
    private void button(LinearLayout parent,String label,boolean primary,Runnable action){
        var button=ui.button(label,primary);
        parent.addView(button,ui.full(12));
        button.setOnClickListener(v->{if(!busy)action.run();});
    }
    private void button(String label,Runnable action){button(panel,label,false,action);}
    private void button(String label,boolean primary,Runnable action){button(panel,label,primary,action);}
    private LinearLayout sectionCard(String title,String badgeText,int badgeColor){
        var card=ui.group(panel,10);ui.pad(card,16,12);
        var head=ui.stack(true);
        var h=ui.text(title,SECTION,INK,true);h.setLetterSpacing(-.01f);h.setAccessibilityHeading(true);
        head.addView(h,new LinearLayout.LayoutParams(0,-2,1));
        if(badgeText!=null&&!badgeText.isEmpty()){
            var b=ui.badge(badgeText,badgeColor);
            var blp=ui.size(-2,-2);blp.leftMargin=ui.dp(8);
            head.addView(b,blp);
        }
        card.addView(head,ui.full(0));
        return card;
    }
    private void render(String state,String message){
        panel.removeAllViews();
        mode=state;
        boolean unpaired="unpaired".equals(state);
        boolean moving="transfer".equals(state)||"transferred".equals(state);
        boolean setup=unpaired&&!PhoneHost.LOCAL;
        boolean paused="paused".equals(state);
        // Only a working link on the phone that keeps the history has more than one page.
        if(!PhoneHost.LOCAL||unpaired||moving||paused||"import".equals(state))part=null;
        bar(setup||moving?"Move history to this phone":"backups".equals(part)?"Encrypted backups":"return".equals(part)?"Return to desktop":"Computer link");
        more.setVisibility(part==null&&!unpaired&&!moving&&!paused?View.VISIBLE:View.GONE);
        var prefs=DesktopJob.prefs(this);
        String current=paused?"Paused":setup?(HomeDevices.paired(this)?"Your Mac is still primary":"Set up phone storage")
            :moving?"One-time transfer":unpaired?"Phone only":"Computer linked";
        String badgeLabel=paused?"Paused":moving?"Transfer":unpaired?"Phone only":"Linked";
        int badgeColor=paused?WARN:moving||!unpaired?ACCENT:SOFT;
        ui.styleBadge(statusBadge,badgeLabel,badgeColor);

        var statusCard=ui.group(panel,4);ui.pad(statusCard,16,14);
        status=ui.text(message.isEmpty()?current:message,BODY,INK,true);
        status.setLineSpacing(0,1.3f);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusCard.addView(status,ui.full(0));

        if(paused){
            var card=sectionCard("Return to desktop paused phone recording","Paused",WARN);
            ui.note(card,"On your computer, finish the return with the code above. Changed your mind? Cancel the return there first, then resume here.",8);
            button(card,"Resume after cancelling return",false,()->task("Checking computer…",()->PhoneHost.call(this,"desktop","resume")));
            return;
        }
        if("transferred".equals(state)){
            var card=sectionCard("Ready to switch","Verified",ACCENT);
            ui.note(card,"Your history is verified.",8);
            button(card,"Finish phone-only setup",true,()->startImport(null,true));
            return;
        }
        if(setup){
            var step1=sectionCard("1. Go to your Mac",null,SOFT);
            ui.note(step1,"In BodyReadout Transfer, choose a passphrase and click Prepare transfer. You’ll need it here.",8);
            ui.note(step1,"No window? Click Move history to phone in BodyReadout.",8);
            if(canRequestMove())button(step1,"Open on Mac again",false,this::requestMove);
            var step2=sectionCard("2. Scan the QR code",null,SOFT);
            ui.note(step2,"Then enter the eight digits beside it within two minutes.",8);
            scanButton(step2);
            if(HomeDevices.paired(this))return;
            ui.heading(panel,"No Mac history to import?",false);
        }
        if(!PhoneHost.LOCAL&&!moving){
            boolean original=HomeDevices.paired(this);
            if(!setup)ui.note(panel,original?"Your Mac is still primary. Finish uploads and watch transfers before importing its history. Your existing pairing stays saved.":"Your current setup stays active until you confirm a switch.",10);
            if("linked".equals(state)||setup){
                button(setup?"Start without Mac history":"Use this phone as server",()->{
                    var dlg=new AlertDialog.Builder(this).setTitle("Switch to phone storage?")
                        .setMessage("New records will stay on this phone. If you want your Mac history here, cancel and import it first. Switching back requires a verified return.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Switch",(d,i)->task("Preparing local storage…",()->{
                            if(!DesktopJob.ready(this))return "Finish all recordings and pending deliveries first.";
                            PhoneHost.call(this,"latest");
                            PhoneHost.activate(this);
                            return "Phone server enabled.";
                        })).create();
                    dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
                });
            }
        }
        if(setup)return;
        if(unpaired){
            var card=sectionCard("Link a computer","Not linked",SOFT);
            ui.note(card,"Records home workouts and keeps encrypted backups.",8);
            if(PhoneHost.LOCAL&&HomeDevices.paired(this)){
                ui.note(card,"Disconnect desktop copies first, so nothing arrives twice.",10).setTextColor(WARN);
                return;
            }
            ui.note(card,"Put both on the same Wi-Fi, then scan the code on your computer.",10);
            scanButton(card);
            button(card,"How to get the QR code",false,()->{
                var dlg=new AlertDialog.Builder(this)
                    .setTitle("Set up a computer link")
                    .setMessage("1. Finish recordings and quit BodyReadout on your computer.\n2. Start a phone link there. It shows a QR code and eight digits.\n3. Scan the code with this phone within two minutes.")
                    .setPositiveButton("Done",null).create();
                dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
            });
            return;
        }
        if("import".equals(state)||moving){
            var card=sectionCard("Import history","Ready",ACCENT);
            ui.note(card,"Enter the passphrase you chose on your computer.",8);
            ui.note(card,"This phone’s history must be empty.",8);
            button(card,"Import desktop history",true,()->prompt(moving?"transfer":"import",null));
            if(moving)return;
        }else if(PhoneHost.LOCAL){
            long last=prefs.getLong("checked",0),backup=prefs.getLong("backup",0);
            boolean enabled=prefs.contains("secret");
            boolean failed=prefs.getBoolean("failed",false);
            if("backups".equals(part)){
                var card=sectionCard("Daily backups",enabled?"On":"Off",enabled?ACCENT:SOFT);
                ui.note(card,"Daily, keeping the latest three. Store the passphrase somewhere safe.",8);
                if(backup!=0)ui.note(card,"Last backup · "+Latest.when(this,backup),8);
                if(enabled)button(card,"Stop automatic backups",false,()->task("Stopping…",()->{
                    DesktopJob.forgetSecret(this);return "Automatic backups off. Existing copies remain on the computer.";
                }));
                else button(card,"Enable daily backups",true,()->prompt("enable",null));
                return;
            }
            if("return".equals(part)){
                var card=ui.group(panel,10);ui.pad(card,16,14);
                ui.note(card,"Stop all recording first. On your computer, start the link in return mode, then send the final backup from here.",0).setTextColor(INK);
                button(card,"Send final backup",false,()->prompt("return",null));
                return;
            }
            if(failed)ui.styleBadge(statusBadge,"Fix",WARN);
            ui.note(statusCard,last==0?"Not checked yet":"Last check · "+Latest.when(this,last),6);
            if(failed)ui.note(statusCard,"Last check didn’t finish. Check Wi-Fi and free space.",6).setTextColor(WARN);
            button(enabled?"Sync and back up now":"Sync now",true,()->task("Contacting computer…",()->DesktopJob.pull(this,true)));
            var list=ui.group(panel,10);
            ui.row(list,R.drawable.ic_workout,ACCENT,"Home equipment","Choose what records each machine",
                v->startActivity(new Intent(this,DevicesActivity.class).putExtra("gym",true)));
            ui.row(list,R.drawable.ic_shield,ACCENT,"Encrypted backups",backup==0?"":"Last backup · "+Latest.when(this,backup),v->open("backups"))
                .state(enabled?"On":"Off",enabled?ACCENT:SOFT);
            ui.row(list,R.drawable.ic_laptop,ACCENT,"Return to desktop","Make your computer the main copy again",v->open("return"));
        }
    }
    private void disconnect(){
        var dlg=new AlertDialog.Builder(this).setTitle("Disconnect this phone?")
            .setMessage("Backups and recordings on the computer stay there. Remove this phone on the computer too, so the old link stops working.")
            .setNegativeButton("Cancel",null).setPositiveButton("Disconnect",(d,i)->task("Disconnecting…",()->{
                DesktopJob.forgetSecret(this);
                PhoneHost.call(this,"desktop","disconnect");
                DesktopJob.prefs(this).edit().clear().commit();return "Disconnected. History stays on this phone.";
            })).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dlg.show();
    }
    private void scanButton(LinearLayout parent){
        button(parent,"Scan computer code",true,()->startActivityForResult(new Intent(this,PairScan.class).putExtra("computerLink",true),SCAN));
    }
    @Override public Object onRetainNonConfigurationInstance(){return historyImport;}
    @Override protected void onStart(){
        super.onStart();
        if(historyImport!=null)historyImport.observe(this);
    }
    @Override protected void onStop(){
        if(historyImport!=null)historyImport.observe(null);
        if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        super.onStop();
    }
    private void startImport(String password,boolean oneTime){
        if(busy)return;
        historyImport=new HistoryImport();
        historyImport.observe(this);
        historyImport.start(getApplicationContext(),password,oneTime);
    }
    void progress(String phase,int percent){
        if(progressDialog==null){
            busy=true;
            var content=ui.stack(false);
            content.setBackgroundColor(NightUi.BG);
            ui.pad(content,22,22);
            ui.heading(content,"Importing history",true);
            step=ui.note(content,"",14);
            step.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            var tint=android.content.res.ColorStateList.valueOf(NightUi.ACCENT);
            bar.setProgressTintList(tint);
            bar.setIndeterminateTintList(tint);
            content.addView(bar,ui.full(14));
            amount=ui.note(content,"",4);
            ui.note(content,"Keep this screen and the transfer window on your Mac open. Stay on the same Wi-Fi.",16);
            var scroll=new ScrollView(this);
            scroll.addView(content);
            progressDialog=new AlertDialog.Builder(this).setView(scroll).setCancelable(false).create();
            progressDialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            progressDialog.show();
        }
        String label=switch(phase){
            case "download" -> "1 of 4 · Downloading from your Mac";
            case "restore" -> percent==100?"2 of 4 · Checking your restored history":"2 of 4 · Restoring history";
            case "confirm" -> "3 of 4 · Confirming with your Mac";
            case "finish" -> "4 of 4 · Setting up this phone";
            default -> "Connecting to your Mac…";
        };
        ui.set(step,label);
        boolean measured=percent>=0&&percent<100;
        bar.setIndeterminate(!measured);
        if(measured)bar.setProgress(percent);
        ui.set(amount,measured?percent+"%":"");
        amount.setVisibility(measured?View.VISIBLE:View.GONE);
    }
    void importEnded(String error){
        historyImport.observe(null);
        historyImport=null;
        if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        busy=false;
        if(error!=null){
            task(error,()->error);
            return;
        }
        startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK|Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
    @Override protected void onActivityResult(int request,int result,Intent intent){
        super.onActivityResult(request,result,intent);
        if(request==SCAN&&result==RESULT_OK&&intent!=null)prompt("pair",intent.getStringExtra("receiver"));
    }
    private EditText field(boolean code){
        EditText e=ui.field(code?"Eight-digit code":"Passphrase · 12 or more characters");
        e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setSingleLine(true);
        e.setInputType(code?18:129);
        return e;
    }
    private void prompt(String action,String descriptor){
        boolean code="pair".equals(action),transfer="transfer".equals(action),importing=transfer||"import".equals(action);
        var box=ui.stack(false);ui.pad(box,20,10);
        var first=field(code);box.addView(first,ui.full(0));
        var repeat=field(false);repeat.setHint("Repeat passphrase");
        if(!code&&!importing)box.addView(repeat,ui.full(10));
        var dialog=new AlertDialog.Builder(this).setTitle(code?"Link this computer?":importing?"Make this phone primary?":"Protect your backup")
            .setMessage(code?"Enter the eight-digit code on your computer. It expires after two minutes.":importing?"Enter the migration passphrase you chose on your Mac. Existing history cannot be overwritten.":"Keep this passphrase separately. It cannot be reset.")
            .setView(box).setNegativeButton("Cancel",null).setPositiveButton(importing?"Import":"Continue",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String pass=first.getText().toString();
            if(code?!pass.matches("[0-9]{8}"):pass.length()<12||!importing&&!pass.contentEquals(repeat.getText())){
                first.setError("Check the length and confirmation.");return;
            }
            first.setText("");repeat.setText("");dialog.dismiss();
            if(importing){startImport(pass,transfer);return;}
            task("Checking history and connection…",()->{
                if(!DesktopJob.wifi(this))throw new IOException();
                if(code){
                    var peer=ReceiverCode.parse(descriptor);
                    if(PhoneHost.LOCAL&&HomeDevices.paired(this))throw new IOException();
                    try{
                        String next=PhoneHost.call(this,"desktop","pair",peer.host(),peer.cert(),pass);
                        return "transfer".equals(next)?"Code accepted · Ready to import":"Computer linked.";
                    }catch(RuntimeException e){
                        return "Check Wi-Fi and the eight-digit code. If it expired, get a new code on your computer and scan again.";
                    }
                }
                if(!DesktopJob.ready(this))return "Finish recording, stop watch reception and retry pending uploads first.";
                if("enable".equals(action)){
                    DesktopJob.enable(this,pass);
                    return DesktopJob.pull(this,true);
                }
                PhoneHost.call(this,"desktop","return",pass);
                return "Return staged.";
            });
        });
    }
    interface Work{String run()throws Exception;}
    private void task(String text,Work job){
        if(busy)return;
        boolean wasLocal=PhoneHost.LOCAL;
        busy=true;status.setText(text);
        DesktopJob.worker.execute(()->{
            String result;
            try{result=job.run();}
            catch(Exception error){result="Incomplete. Check Wi-Fi, desktop mode, passphrase, pending sessions and free space. Import needs an empty phone.";}

            try{
                String mode=PhoneHost.call(this,"desktop","status");
                String display="paused".equals(mode)?(DesktopJob.ready(this)?
                    "Return code · "+PhoneHost.call(this,"desktop","code"):"Pending imports. Cancel the return and retry."):result;
                DesktopJob.schedule(this);
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    if(!wasLocal&&PhoneHost.LOCAL){
                        Toast.makeText(this,display,Toast.LENGTH_LONG).show();
                        startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK|Intent.FLAG_ACTIVITY_NEW_TASK));
                        finish();return;
                    }
                    busy=false;render(mode,display);
                });
            }catch(Exception e){
                runOnUiThread(()->{busy=false;status.setText("Cannot read link settings. Check storage.");});
            }
        });
    }
}
