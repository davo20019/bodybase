package dev.loor.night;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import androidx.wear.remote.interactions.RemoteActivityHelper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import javax.net.ssl.SSLSocket;

/** One outbound pinned TLS subscription. Only the Mac has the watch signing key. */
public final class WorkoutRelay extends Service {
    private static final String PREF="workoutRelay";
    private static final int SERVICE=8471, ISSUE=8472;
    private volatile boolean closed;
    private volatile SSLSocket socket;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Object changed=new Object();
    private final ConnectivityManager.NetworkCallback network=new ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(Network n){wake();}
        @Override public void onLost(Network n){wake();}
    };
    static boolean enabled(Context c){return c.getSharedPreferences("controls",0).getBoolean(PREF,!PhoneHost.LOCAL);}
    static void refresh(Context c){
        Intent intent=new Intent(c,WorkoutRelay.class);
        if(PhoneHost.LOCAL || !enabled(c) || !c.getSharedPreferences("mac",0).contains("token")){
            c.stopService(intent);return;
        }
        try{c.startForegroundService(intent);}catch(RuntimeException ignored){/* retry on next foreground launch */}
    }
    public static final class Restore extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent i){refresh(c);GymService.restore(c);EcgService.restore(c);}
    }
    private void wake(){synchronized(changed){changed.notifyAll();}}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onCreate(){
        super.onCreate();
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("workout_link","Workout connection",NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel("workout_issue","Workout heart rate",NotificationManager.IMPORTANCE_DEFAULT));
        var show=PendingIntent.getActivity(this,SERVICE,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        startForeground(SERVICE,new Notification.Builder(this,"workout_link")
            .setSmallIcon(R.drawable.ic_watch).setContentTitle("Automatic workout pulse")
            .setContentText("Listening for your Mac on home Wi-Fi").setContentIntent(show)
            .setOngoing(true).setOnlyAlertOnce(true).build(),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        worker.execute(this::run);
    }
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(!enabled(this)){stopSelf();return START_NOT_STICKY;}
        return START_STICKY;
    }
    private void run(){
        int delay=2;
        while(!closed && enabled(this)){
            try{
                Push.connected(this,18772,"RELAY ",this::listen);
            }catch(Exception ignored){/* no logs containing links or addresses */}
            boolean connected=socket!=null;
            socket=null;
            if(connected)delay=2;
            synchronized(changed){
                if(closed)return;
                try{changed.wait(delay*1000L);}catch(InterruptedException ex){return;}
            }
            delay=Math.min(60,delay*2);
        }
    }
    private void listen(SSLSocket s,OutputStream out)throws Exception{
        socket=s;
        // The paired Mac is reachable again. Don't wait for the next scheduled retry.
        if(GymStore.pending(this).length>0)PressureSync.retry(this);
        s.setSoTimeout(50000);
        BufferedReader reader=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.US_ASCII));
        while(!closed){
            String line=reader.readLine();
            if(line==null || closed || !enabled(this))return;
            boolean ok=true;
            if(line.matches("notice/[a-f0-9]{32}"))notice(line.substring(7));
            else if(line.matches("workoutpulse://workout-v1/(start|stop)/[a-f0-9]{32}/[0-9]{13}/[a-f0-9]{64}")){
                Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(line)).addCategory(Intent.CATEGORY_BROWSABLE);
                try{
                    new RemoteActivityHelper(this,getMainExecutor()).startRemoteActivity(view,null).get(10,TimeUnit.SECONDS);
                }catch(Exception | LinkageError e){ok=false;}
            }else if(!line.equals("ping"))return;
            out.write((ok?"ok\n":"failed\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
    }
    private void notice(String id){
        var p=getSharedPreferences("controls",0);
        if(id.equals(p.getString("workoutNotice","")))return;
        p.edit().putString("workoutNotice",id).apply();
        getSystemService(NotificationManager.class).notify(ISSUE,new Notification.Builder(this,"workout_issue")
            .setSmallIcon(R.drawable.ic_watch).setContentTitle("Workout pulse unavailable")
            .setContentText("Check watch fit, battery, Night and Wi-Fi.").setTimeoutAfter(60000).build());
    }
    @Override public void onDestroy(){
        closed=true;
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        SSLSocket s=socket;
        if(s!=null)new Thread(()->{try{s.close();}catch(IOException ignored){}}).start();
        wake();worker.shutdownNow();
        super.onDestroy();
    }
}
