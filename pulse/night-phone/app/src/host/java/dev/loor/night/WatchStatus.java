package dev.loor.night;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.widget.LinearLayout;
import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** On Today only when the paired watch needs something. Everything else lives on the Watch page. */
final class WatchStatus implements Runnable {
    private static final ExecutorService files=Executors.newSingleThreadExecutor();
    private final NightUi ui;
    private final NightUi.Row row;
    private final SharedPreferences receipts;
    private static final long OVERDUE=24*3600000L;
    private final LinearLayout group;
    private long latestFile,renderAfter;

    WatchStatus(NightUi ui,LinearLayout parent){
        this.ui=ui;
        receipts=ui.a.getSharedPreferences("watch-status",0);
        group=ui.group(parent,12);
        group.setVisibility(android.view.View.GONE);
        row=ui.row(group,R.drawable.ic_watch,NightUi.ACCENT,"Watch","",
            v->ui.a.startActivity(new Intent(ui.a,HostActivity.class).putExtra("settingsPage","watch")));
        // Older installations have files but no sync receipts. An imported file is not a sync.
        if(!receipts.contains("last"))files.execute(()->{
            long latest=latestWatchFile(new File(ui.a.getNoBackupFilesDir(),"history/health"));
            ui.a.runOnUiThread(()->{latestFile=latest;renderAfter=0;});
        });
    }

    private static long latestWatchFile(File home){
        long since=new File(home,"watch.token").lastModified();
        if(since==0)return 0;
        long latest=0;
        File[] folders=new File(home,"sessions").listFiles();
        if(folders!=null)for(File folder:folders)latest=Math.max(latest,newest(folder,".gz"));
        latest=Math.max(latest,newest(new File(home,"oxygen"),"-spot.json"));
        return latest>since?latest:0;
    }

    private static long newest(File dir,String suffix){
        File[] files=dir.listFiles((folder,name)->name.endsWith(suffix));
        long last=0;
        if(files!=null)for(File file:files)last=Math.max(last,file.lastModified());
        return last;
    }

    private String when(long time){
        if(DateUtils.isToday(time))return android.text.format.DateFormat.getTimeFormat(ui.a).format(new java.util.Date(time));
        return DateUtils.formatDateTime(ui.a,time,DateUtils.FORMAT_SHOW_DATE|
            DateUtils.FORMAT_SHOW_TIME|DateUtils.FORMAT_ABBREV_MONTH);
    }

    // Called by the existing foreground Today refresh. No background polling or receiver startup.
    @Override public void run(){
        long now=SystemClock.elapsedRealtime();
        if(now<renderAfter)return;
        renderAfter=now+3000;
        long paired=new File(ui.a.getNoBackupFilesDir(),"history/health/watch.token").lastModified();
        long last=Math.max(receipts.getLong("last",0),receipts.contains("last")?0:latestFile);
        boolean off=!WatchReceiver.enabled(),live=WatchReceiver.connected();
        boolean overdue=!live&&System.currentTimeMillis()-Math.max(last,paired)>OVERDUE;
        boolean needed=paired>0&&(off||overdue);
        group.setVisibility(needed?android.view.View.VISIBLE:android.view.View.GONE);
        if(!needed)return;
        ui.set(row.name,off?"Watch sync is off":"Watch hasn’t synced");
        row.subtitle(last>0?"Last sync · "+when(last):"No sync yet");
        row.state("Fix",NightUi.WARN);
    }
}
