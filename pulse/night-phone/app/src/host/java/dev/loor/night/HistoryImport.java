package dev.loor.night;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/** One import on the desktop worker. Rotation replaces the observer, never the transfer. */
public final class HistoryImport {
    private final Handler main=new Handler(Looper.getMainLooper());
    private DesktopActivity screen;
    private String stage="connect",error;
    private int percent=-1;
    private boolean finished;
    private volatile String workerStage="connect";

    void observe(DesktopActivity activity){
        screen=activity;
        display();
    }
    private void display(){
        if(screen==null)return;
        if(finished)screen.importEnded(error);
        else screen.progress(stage,percent);
    }

    // Called by the embedded reader only when the phase or whole percentage changes.
    public void update(String step,int value){
        workerStage=step;
        main.post(()->{stage=step;percent=value;display();});
    }

    void start(Context app,String password,boolean oneTime){
        DesktopJob.worker.execute(()->{
            String failure;
            try{failure=run(app,password,oneTime);}
            catch(Exception e){
                failure=switch(workerStage){
                    case "restore" -> "Couldn’t restore the archive. Check your passphrase, free space and that local history is empty.";
                    case "confirm" -> "History restored. Reconnect to the Mac and retry the import to confirm it. Your history won’t be copied twice.";
                    case "finish" -> "History verified. Reopen setup to finish switching to this phone.";
                    default -> "Download interrupted. Check Wi-Fi and free space, then try again with the Mac transfer window open.";
                };
            }
            String result=failure;
            main.post(()->{error=result;finished=true;display();});
        });
    }
    private String run(Context app,String password,boolean oneTime)throws Exception{
        if(!DesktopJob.ready(app))return "Finish recording, stop watch reception and retry pending uploads first.";
        if(password!=null){
            if(!DesktopJob.wifi(app))return "Connect to the same private Wi-Fi as your Mac and try again.";
            PhoneHost.importHistory(app,password,this);
        }
        update("finish",-1);
        String latest=PhoneHost.call(app,"latest");
        PhoneHost.activate(app);
        app.getSharedPreferences("latest",0).edit().clear().commit();
        Latest.accept(app,latest);
        if(oneTime)PhoneHost.call(app,"desktop","disconnect");
        app.getSharedPreferences("history-mode",0).edit().putBoolean("import-complete",oneTime).commit();
        return null;
    }
}
