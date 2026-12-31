package dev.loor.pulse;

import android.content.*;
import dev.loor.brand.WatchPipe;
import android.net.*;
import android.os.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;

/** Short, authenticated messages only. Never queue an instruction to turn on a microphone. */
final class SleepSignal {
    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final String session;
    private final ConnectivityManager cm;
    private final NetworkRequest request=new NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
    private volatile boolean stopped;
    private Attempt active;
    private boolean disabled,accepted;
    private int failures,stopRetries;
    private final Runnable next=()->send(accepted?"renew":"start");

    private final boolean elapsedRenewal;
    private long renewAt=Long.MAX_VALUE;
    boolean busy(){return active!=null || (failures>0 && failures<=2 && !disabled);}
    void poll(long now){
        if(now>=renewAt && !stopped && active==null){
            renewAt=Long.MAX_VALUE;
            next.run();
        }
    }
    SleepSignal(Context context,String session,boolean elapsedRenewal){
        this.elapsedRenewal=elapsedRenewal;
        app=context.getApplicationContext();
        this.session=session;
        cm=app.getSystemService(ConnectivityManager.class);
        next.run();
    }
    void stop(){
        if(stopped)return;
        stopped=true;
        main.removeCallbacks(next);
        if(active!=null)active.finish(-1);
        if(!disabled)send("stop");
    }

    private void send(String verb){
        if(!verb.equals("stop")&&stopped)return;
        Attempt attempt=new Attempt(verb);
        active=attempt;
        if(PhoneRadio.permitted(app)){
            main.postDelayed(attempt.timeout,18000);
            new Thread(attempt::radio,"Sleep Bluetooth").start();
        }else attempt.wifi();
    }

    // requestNetwork's timeout ends at onAvailable. Bound the exchange too,
    // including TLS writes, and never let a late reply schedule another renewal.
    private final class Attempt extends ConnectivityManager.NetworkCallback {
        final String verb;
        final Runnable timeout=()->finish(-1);
        Network selected;
        volatile boolean done;
        volatile Socket pending;

        Attempt(String verb){this.verb=verb;}
        void wifi(){
            if(done)return;
            main.removeCallbacks(timeout);
            try{cm.requestNetwork(request,this,main,12000);}
            catch(RuntimeException e){finish(-1);}
        }
        void radio(){
            synchronized(PhoneRadio.class){
                if(done)return;
                var prefs=app.getSharedPreferences("mac",0);
                var session=PhoneRadio.open(app,WatchPipe.REQUEST,prefs.getString("cert",""),
                    prefs.getString("token",""),false);
                if(session==null){main.post(this::wifi);return;}
                int reply=-1;
                try(var socket=session.socket()){
                    pending=socket;
                    if(!done)reply=signal(socket,verb);
                }catch(Exception ignored){}
                finally{pending=null;}
                int result=reply;
                main.post(()->finish(result));
            }
        }
        @Override public void onUnavailable(){finish(-1);}
        @Override public void onLost(Network network){
            if(network.equals(selected))finish(-1);
        }
        @Override public void onAvailable(Network network){
            if(done)return;
            if(selected!=null){
                if(!network.equals(selected))finish(-1);
                return;
            }
            selected=network;
            main.postDelayed(timeout,15000);
            new Thread(()->{
                int reply=-1;
                try(var raw=network.getSocketFactory().createSocket()){
                    pending=raw;
                    if(!done)reply=exchange(raw,verb);
                }catch(Exception ignored){}
                finally{pending=null;}
                int result=reply;
                main.post(()->finish(result));
            },"Sleep signal").start();
        }
        void finish(int reply){
            if(done)return;
            done=true;
            active=null;
            main.removeCallbacks(timeout);
            try{cm.unregisterNetworkCallback(this);}catch(RuntimeException ignored){}
            WifiLink.cancelSocket(pending);
            complete(verb,reply);
        }
    }

    private void complete(String verb,int reply){
        if(verb.equals("stop")){
            if(reply<0 && stopRetries++<2)main.postDelayed(()->send("stop"),3000);
            return;
        }
        if(stopped)return;
        if(reply==6){disabled=true;return;}
        if(reply==5){
            accepted=true;
            failures=0;
            if(elapsedRenewal)renewAt=SystemClock.elapsedRealtime()+5*60000L;
            else main.postDelayed(next,5*60000L);
        }else if(++failures<=2){
            main.postDelayed(next,5000);
        }
    }

    private int exchange(Socket raw,String verb)throws Exception{
        var prefs=app.getSharedPreferences("mac",0);
        if(!prefs.getBoolean("phone",false))return 6;
        raw.connect(new InetSocketAddress(prefs.getString("ip",""),WifiLink.PORT),3500);
        raw.setSoTimeout(5000);
        try(var socket=PhoneRadio.authenticate(raw,WifiLink.context(prefs.getString("cert","")),
                prefs.getString("token",""),false).socket()){
            return signal(socket,verb);
        }
    }
    private int signal(SSLSocket socket,String verb)throws Exception{
        if(stopped&&!"stop".equals(verb))return 6;
        var out=socket.getOutputStream();
        String line="N "+verb+" "+session+" "+System.currentTimeMillis()+"\n";
        out.write(line.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return socket.getInputStream().read();
    }
}
