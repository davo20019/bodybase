package dev.loor.night;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.util.concurrent.*;

/** The foreground session survives Wi-Fi loss. Only the authenticated listener is rebound. */
public final class WatchReceiver extends Service {
    // Close the old Python listener and join its thread before attempting another bind.
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private ConnectivityManager cm;
    private volatile WatchBluetooth radio;
    static boolean bluetoothReady(){
        var receiver=active;
        var current=receiver==null?null:receiver.radio;
        return current!=null&&current.ready();
    }
    private WatchWifi home;
    private Network binding;
    private int generation,retryMs=2000;
    private boolean registered;
    private volatile boolean closed;
    private volatile int connections;
    static volatile String address;
    private static volatile WatchReceiver active;
    static boolean enabled(){return active!=null;}
    static boolean connected(){
        WatchReceiver receiver=active;
        return receiver!=null && receiver.connections>0;
    }
    // Called by the receiver event loop. Only accepted watch uploads advance the clock.
    public void watchEvent(String event){
        if(closed)return;
        switch(event){
            case "connected" -> connections++;
            case "disconnected" -> connections--;
            case "synced","bluetooth_synced" -> {
                boolean viaRadio=event.equals("bluetooth_synced");
                if(viaRadio)bluetoothReceipts++;
                getSharedPreferences("watch-status",0).edit().putBoolean("bluetooth",viaRadio)
                    .putLong("last",System.currentTimeMillis()).apply();
            }
            // Persist a fallback in case Android stops the immediate Python refresh.
            case "night_final" -> worker.execute(()->HistoryJob.schedule(this,true));
        }
    }
    private volatile int bluetoothReceipts;
    @Override protected void dump(java.io.FileDescriptor fd,java.io.PrintWriter out,String[] args){
        out.println("bluetoothReady="+bluetoothReady()+" bluetoothReceipts="+bluetoothReceipts);
    }
    private volatile long liveAt;
    private volatile int bpm;
    // Manual Live pulse is display-only. Never backfill stale readings into a workout.
    public void livePulse(int value){
        bpm=value>0&&value<=300?value:0;
        liveAt=SystemClock.elapsedRealtime();
    }
    static int livePulse(){
        var receiver=active;
        if(receiver==null||receiver.connections==0||SystemClock.elapsedRealtime()-receiver.liveAt>5000)return 0;
        return receiver.bpm;
    }
    public boolean dayPulse(String body){
        if(closed||active!=this||!PhoneHost.LOCAL||PhoneHost.paused(this))return false;
        try{
            long now=System.currentTimeMillis();
            var points=dev.loor.brand.PulseWindow.decode(body,now);
            dev.loor.brand.PulseStore.get(this).save(points,now);
            return true;
        }catch(RuntimeException e){return false;}
    }
    public String workoutDisplay(String key){
        return !closed&&active==this?GymService.display.watch(key,SystemClock.elapsedRealtime()):"";
    }
    public boolean sleepEvent(String verb,String session){
        return !closed && active==this && Listen.fromWatch(verb,session);
    }
    public IBinder onBind(Intent intent){return null;}

    static WatchWifi wifi(ConnectivityManager cm,Network network){
        if(network==null)return null;
        var caps=cm.getNetworkCapabilities(network);
        if(caps==null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED))return null;
        var links=cm.getLinkProperties(network);
        if(links==null)return null;
        String ip=null, gateway="", router6="", local6="";
        for(var link:links.getLinkAddresses()){
            var a=link.getAddress();
            if(ip==null && a instanceof Inet4Address && a.isSiteLocalAddress())ip=a.getHostAddress();
            if(a instanceof Inet6Address && a.isLinkLocalAddress())local6=a.getHostAddress();
        }
        for(var route:links.getRoutes()){
            if(!route.isDefaultRoute() || !route.hasGateway())continue;
            var a=route.getGateway();
            if(a instanceof Inet4Address)gateway=a.getHostAddress();
            if(a instanceof Inet6Address)router6=a.getHostAddress();
        }
        return ip==null?null:new WatchWifi(network.getNetworkHandle(),ip,gateway,router6,local6);
    }

    private final ConnectivityManager.NetworkCallback changes=new ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(Network network){changed();}
        @Override public void onLost(Network network){changed();}
        @Override public void onLinkPropertiesChanged(Network network,LinkProperties lp){changed();}
        @Override public void onCapabilitiesChanged(Network network,NetworkCapabilities caps){changed();}
    };
    private final Runnable check=this::reconcile;
    private void changed(){
        if(closed)return;
        main.removeCallbacks(check);
        main.post(check);
    }
    private void reconcile(){
        if(closed||radio==null)return;
        Network current=cm.getActiveNetwork();
        boolean allowed=home.accepts(wifi(cm,current));
        if(binding!=null && (!allowed || !binding.equals(current))){
            ++generation;
            binding=null;
            address=null;
            worker.execute(this::unbindWifi);
            status("Watch receiver on · Away from Wi-Fi");
        }
        if(!allowed || binding!=null)return;
        binding=current;
        int attempt=++generation;
        status("Connecting to Wi-Fi");
        worker.execute(()->{
            boolean ok=false;
            try{
                if(!closed && home.accepts(wifi(cm,cm.getActiveNetwork()))){
                    PhoneHost.call(this,"watch_wifi",home.address());
                    ok=true;
                }
            }catch(RuntimeException e){unbindWifi();}
            boolean started=ok;
            main.post(()->{
                if(closed || attempt!=generation)return;
                if(!started){
                    binding=null;
                    status("Waiting to reconnect · Retrying automatically");
                    main.removeCallbacks(check);
                    main.postDelayed(check,retryMs);
                    retryMs=Math.min(60000,retryMs*2);
                }else{
                    reconcile();
                    if(attempt!=generation)return;
                    retryMs=2000;
                    address=home.address();
                    status("Watch receiver on · Private Wi-Fi available");
                }
            });
        });
    }
    private void unbindWifi(){
        try{PhoneHost.call(this,"watch_wifi","");}
        catch(RuntimeException e){
            // Never leave an unconfirmed LAN binding running.
            main.post(()->{if(!closed)stopSelf();});
        }
    }
    private void startLinks(){
        if(closed)return;
        worker.execute(()->{
            try{
                int port=PhoneHost.startWatch(this);
                if(closed)return;
                radio=new WatchBluetooth(this,port);
                main.post(()->{
                    if(closed)return;
                    status("Watch receiver on");
                    changed();
                });
            }catch(RuntimeException e){
                main.post(()->{
                    if(closed)return;
                    status("Retrying watch receiver");
                    main.postDelayed(this::startLinks,10000);
                });
            }
        });
    }
    private void status(String text){
        var stop=PendingIntent.getService(this,8510,new Intent(this,WatchReceiver.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        var open=PendingIntent.getActivity(this,8511,new Intent(this,HostActivity.class).putExtra("settingsPage","watch"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(8510,new Notification.Builder(this,"watch_transfer")
            .setSmallIcon(R.drawable.ic_watch).setContentTitle("BodyReadout · Watch transfer")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build());
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent!=null && "stop".equals(intent.getAction())){
            ResumeConnections.forget(this,getClass());
            stopSelf();
            return START_NOT_STICKY;
        }
        if(home!=null)return START_STICKY;
        var nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("watch_transfer","Watch transfer",NotificationManager.IMPORTANCE_LOW));
        status("Starting watch receiver");
        cm=getSystemService(ConnectivityManager.class);
        boolean restore=intent==null||ResumeConnections.restoring(intent);
        home=restore?ResumeConnections.original(this,getClass()):wifi(cm,cm.getActiveNetwork());
        // Starting away from home never authorizes a later arbitrary Wi-Fi network.
        if(!restore&&home==null&&WatchBluetooth.permitted(this))home=new WatchWifi(-1,"","","","");
        if(home==null||!PhoneHost.LOCAL||PhoneHost.paused(this)){stopSelf();return START_NOT_STICKY;}
        active=this;
        cm.registerDefaultNetworkCallback(changes,main);
        registered=true;
        if(!restore)ResumeConnections.remember(this,getClass(),home);
        startLinks();
        return START_STICKY;
    }
    @Override public void onDestroy(){
        closed=true;
        ResumeConnections.forget(this,getClass());
        if(registered)cm.unregisterNetworkCallback(changes);
        if(active==this){active=null;address=null;Listen.receiverStopped();}
        main.removeCallbacksAndMessages(null);
        worker.execute(()->{
            if(radio!=null)radio.close();
            PhoneHost.call(this,"watch_stop");
            HistoryJob.schedule(this,true);
        });
        super.onDestroy();
    }
}
