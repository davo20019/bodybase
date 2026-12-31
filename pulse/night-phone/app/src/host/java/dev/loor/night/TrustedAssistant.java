package dev.loor.night;

import android.app.*;
import android.content.Intent;
import android.net.*;
import android.os.*;
import java.util.concurrent.*;

/** Only a user-started, visible service can keep a trusted connection online. */
public final class TrustedAssistant extends Service {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final int ID=8520;
    private static final String CHANNEL="trusted_assistant";
    private final Handler main=new Handler(Looper.getMainLooper());
    private ConnectivityManager cm;
    private WatchWifi home;
    private boolean registered;
    private volatile boolean closed;
    private Boolean connected;
    static volatile boolean running;
    private static volatile AssistantRadio radio;
    static boolean bluetoothReady(){
        AssistantRadio link=radio;
        return link!=null&&link.ready();
    }
    @Override protected void dump(java.io.FileDescriptor fd,java.io.PrintWriter out,String[] args){
        AssistantRadio link=radio;
        out.println("wifi="+wifiReady+" bluetooth="+bluetoothReady()
            +" channel="+(link==null?0:link.channel)+" connections="+(link==null?0:link.connections));
    }
    private String lastStatus="";
    private final Runnable monitor=new Runnable(){
        public void run(){
            if(closed)return;
            boolean wifi=wifiReady,bt=bluetoothReady();
            String next=bt?(wifi?"Bluetooth first · Wi-Fi available":"Sharing by Bluetooth"):
                (wifi?"Sharing on private Wi-Fi":"Waiting for Bluetooth or the original Wi-Fi");
            if(!next.equals(lastStatus)){status(next);lastStatus=next;}
            main.postDelayed(this,4000);
        }
    };
    private volatile boolean wifiReady;
    public IBinder onBind(Intent intent){return null;}

    private final ConnectivityManager.NetworkCallback changes=new ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(Network n){refresh();}
        @Override public void onLost(Network n){refresh();}
        @Override public void onLinkPropertiesChanged(Network n,LinkProperties lp){refresh();}
        @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities c){refresh();}
    };
    private void refresh(){
        if(closed)return;
        boolean online=home!=null&&home.accepts(WatchReceiver.wifi(cm,cm.getActiveNetwork()));
        if(connected!=null && connected==online)return;
        connected=online;
        worker.execute(()->{
            try{
                if(closed)return;
                if(online)PhoneHost.call(this,"resume_trusted",home.address());
                else PhoneHost.call(this,"pause_wifi");
                wifiReady=online;
            }catch(RuntimeException failure){
                wifiReady=false;
                main.postDelayed(()->{if(!closed){connected=null;refresh();}},5000);
            }
        });
    }
    private void status(String text){
        var pause=PendingIntent.getService(this,ID,new Intent(this,TrustedAssistant.class)
            .setAction("pause"),PendingIntent.FLAG_IMMUTABLE);
        var open=PendingIntent.getActivity(this,ID,new Intent(this,HostActivity.class)
            .putExtra("settingsPage","sharing"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(ID,new Notification.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.ic_link).setContentTitle("BodyReadout · Trusted Mac")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(new Notification.Action.Builder(null,"Pause",pause).build()).build());
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null || "pause".equals(intent.getAction())){
            ResumeConnections.forget(this,getClass());
            stopSelf();
            return START_NOT_STICKY;
        }
        if(registered)return START_NOT_STICKY;
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL,"Trusted Mac access",NotificationManager.IMPORTANCE_LOW));
        status("Checking Bluetooth and private Wi-Fi");
        cm=getSystemService(ConnectivityManager.class);
        boolean restore=ResumeConnections.restoring(intent);
        home=restore?ResumeConnections.original(this,getClass()):WatchReceiver.wifi(cm,cm.getActiveNetwork());
        if((home==null && (restore || !AssistantRadio.permitted(this)))
            || (home!=null && !restore && !home.address().equals(intent.getStringExtra("address")))){
            stopSelf();return START_NOT_STICKY;
        }
        running=true;
        worker.execute(()->{
            if(!closed&&AssistantRadio.permitted(this)){
                try{
                    int port=Integer.parseInt(PhoneHost.call(this,"resume_radio"));
                    radio=new AssistantRadio(this,port);
                }catch(RuntimeException ignored){/* The Wi-Fi path is independent. */}
            }
        });
        main.post(monitor);
        cm.registerDefaultNetworkCallback(changes,main);
        registered=true;
        if(!restore && home!=null)ResumeConnections.remember(this,getClass(),home);
        refresh();
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){
        closed=true;
        ResumeConnections.forget(this,getClass());
        running=false;
        if(registered)cm.unregisterNetworkCallback(changes);
        main.removeCallbacks(monitor);
        worker.execute(()->{
            if(radio!=null){radio.close();radio=null;}
            PhoneHost.call(this,"pause_trusted");
        });
        super.onDestroy();
    }
}
