package dev.loor.night;

import android.content.*;
import android.widget.*;
import com.chaquo.python.*;
import com.chaquo.python.android.AndroidPlatform;

final class PhoneHost {
    // Existing installations keep their companion routing through app updates and reboots.
    static volatile boolean LOCAL=BuildConfig.APPLICATION_ID.endsWith(".preview");
    static void initialize(Context c){
        LOCAL=BuildConfig.APPLICATION_ID.endsWith(".preview")||
            c.getSharedPreferences("history-mode",0).getBoolean("phone",false);
    }
    static void activate(Context c)throws java.io.IOException{
        if(LOCAL)return;
        if(!DesktopJob.ready(c))throw new java.io.IOException();
        if(!c.getSharedPreferences("history-mode",0).edit().putBoolean("phone",true).commit())
            throw new java.io.IOException();
        LOCAL=true;
        WorkoutRelay.refresh(c);
    }
    private static PyObject module;
    private static synchronized PyObject runtime(Context c){
        if(module==null){
            Context app=c.getApplicationContext();
            if(!Python.isStarted())Python.start(new AndroidPlatform(app));
            PyObject host=Python.getInstance().getModule("phone_host");
            host.callAttr("start",app.getNoBackupFilesDir().getAbsolutePath());
            module=host;
        }
        return module;
    }
    static boolean paused(Context c){
        return new java.io.File(c.getNoBackupFilesDir(),"return-paused").isFile();
    }
    static void importHistory(Context c,String password,HistoryImport progress){
        runtime(c).callAttr("desktop","import",password,progress);
    }
    static boolean redirect(android.app.Activity a){
        if(!paused(a))return false;
        a.startActivity(new Intent(a,DesktopActivity.class));
        a.finish();
        return true;
    }
    static String call(Context c,String method,String... args){
        if(paused(c)&&!java.util.Set.of("desktop","latest","history","close_dashboard","close_mcp","pause_trusted","pause_wifi","revoke_trusted","trusted_status","watch_stop","maintenance","storage_status").contains(method))
            throw new IllegalStateException("Return in progress");
        PyObject value=runtime(c).callAttr(method,(Object[])args);
        if("save".equals(method)&&HomeDevices.paired(c)){
            try{Mirror.queue(c,args[0]);}
            catch(Exception e){throw new IllegalStateException("Desktop copy pending");}
        }
        return value==null?"":value.toString();
    }
    static boolean watchReady(){return LOCAL&&(WatchReceiver.address!=null||WatchReceiver.bluetoothReady());}
    static void openEcg(Context c,String id){
        c.startActivity(new Intent(c,HostActivity.class).putExtra("dashboard",true).putExtra("ecgId",id));
    }
    /** One Dashboard section, such as "meals" or "journal". False when this phone has no Dashboard. */
    static boolean openDashboard(Context c,String view){
        if(!LOCAL)return false;
        c.startActivity(new Intent(c,HostActivity.class).putExtra("dashboard",true).putExtra("view",view));
        return true;
    }
    static void openWatch(Context c){
        c.startActivity(new Intent(c,HostActivity.class).putExtra("settingsPage","watch"));
    }
    static int startWatch(WatchReceiver receiver){
        if(paused(receiver))throw new IllegalStateException("Return in progress");
        return runtime(receiver).callAttr("watch_start","",receiver).toInt();
    }
    static void assistantClients(NightUi ui,LinearLayout group){
        ui.row(group,R.drawable.ic_laptop,NightUi.ACCENT,"Connected assistants",
            "ChatGPT, Codex and other Mac clients · Access and activity",
            v->ui.a.startActivity(new Intent(ui.a,HostActivity.class).putExtra("settingsPage","clients")));
    }
    static void server(NightUi ui,LinearLayout group){
        if(LOCAL)ui.row(group,R.drawable.ic_phone,NightUi.ACCENT,"Phone server","",
            v->ui.a.startActivity(new Intent(ui.a,HostActivity.class)));
    }
    static Runnable controls(NightUi u,LinearLayout parent){
        if(!LOCAL){
            var setup=u.group(parent,12);
            u.row(setup,R.drawable.ic_phone,NightUi.ACCENT,"Set up phone server",
                HomeDevices.paired(u.a)?"Open the transfer window on your Mac":"Move your history here or start on this phone",
                v->u.a.startActivity(new Intent(u.a,DesktopActivity.class).putExtra("requestMove",true)));
            return null;
        }
        HistoryJob.schedule(u.a,false);
        Mirror.schedule(u.a);
        DesktopJob.schedule(u.a);
        var mode=u.a.getSharedPreferences("history-mode",0);
        if(mode.contains("import-complete")){
            Runnable done=()->mode.edit().remove("import-complete").apply();
            if(mode.getBoolean("import-complete",false)){
                afterTransfer(u,done);
            }else{
                new android.app.AlertDialog.Builder(u.a)
                    .setTitle("History imported")
                    .setMessage("Your history is verified and saved on this phone. Your computer stays linked.")
                    .setCancelable(false)
                    .setPositiveButton("View Dashboard",(d,i)->{
                        done.run();
                        u.a.startActivity(new Intent(u.a,HostActivity.class).putExtra("dashboard",true));
                    })
                    .setNegativeButton("Done",(d,i)->done.run()).show();
            }
        }
        var panel=u.stack(u.roomy());parent.addView(panel,u.full(8));
        u.shortcut(panel,R.drawable.ic_dashboard,"Dashboard",NightUi.ACCENT,true,
            v->u.a.startActivity(new Intent(u.a,HostActivity.class).putExtra("dashboard",true)));
        u.shortcut(panel,R.drawable.ic_training,"Training",NightUi.ACCENT,true,
            v->u.choose("Training",new String[]{"Workout history","Strength training","Routes","Live workout display"},null,-1,
                index->u.a.startActivity(new Intent(u.a,HostActivity.class).putExtra("dashboard",true)
                    .putExtra("section",new String[]{"history","strength","routes","tv"}[index]))));
        return new WatchStatus(u,parent);
    }

    /** Only a confirmed one-time import passes a completion callback. Help never changes setup. */
    static void afterTransfer(NightUi ui,Runnable onDone){
        boolean imported=onDone!=null;
        var scroll=new ScrollView(ui.a);
        var content=ui.stack(false);
        content.setBackgroundColor(NightUi.BG);
        ui.pad(content,18,12);
        scroll.addView(content);
        if(imported){
            ui.heading(content,"History imported",true);
            ui.note(content,"Your history is verified and saved on this phone. Phone only is active.",8);
            ui.row(ui.group(content,14),R.drawable.ic_dashboard,NightUi.ACCENT,"View Dashboard",
                "Check your history, then click Finish on your Mac. Your Mac keeps the originals.",
                v->ui.a.startActivity(new Intent(ui.a,HostActivity.class).putExtra("dashboard",true)));
        }
        ui.heading(content,"Your devices",!imported);
        ui.note(content,"Devices already paired with this phone stay paired.",8);
        var options=ui.group(content,12);
        ui.row(options,R.drawable.ic_watch,NightUi.ACCENT,"Watch",
            "On the watch, tap Mac paired → Switch to phone. If it says Phone paired, you’re set.",
            v->ui.a.startActivity(new Intent(ui.a,HostActivity.class).putExtra("settingsPage","watch")));
        ui.row(options,R.drawable.ic_workout,NightUi.ACCENT,"Workout equipment",
            "Connect machines and sensors that were paired only with your Mac.",
            v->ui.a.startActivity(new Intent(ui.a,DevicesActivity.class).putExtra("gym",true)));
        new android.app.AlertDialog.Builder(ui.a).setView(scroll).setCancelable(!imported)
            .setPositiveButton("Done",(dialog,which)->{if(imported)onDone.run();}).show();
    }
}
