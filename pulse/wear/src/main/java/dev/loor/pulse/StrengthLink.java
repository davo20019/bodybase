package dev.loor.pulse;

import android.content.Context;
import dev.loor.brand.WatchPipe;
import android.net.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import javax.net.ssl.SSLSocket;
import org.json.JSONObject;

/** One foreground exchange with the paired phone. No background retries of a save. */
final class StrengthLink {
    private record Reply(JSONObject body,char route){}
    static JSONObject request(Context context,String request)throws Exception{
        return exchange(context,"R "+request+"\n",null,null).body();
    }
    static char dayPulse(Context context,String packet,String cert,String testWifi)throws Exception{
        var reply=exchange(context,"D "+packet.length()+"\n"+packet,cert,testWifi);
        return reply.body().getBoolean("saved")?reply.route():'-';
    }
    private static Reply exchange(Context context,String wire,String pairedCert,String testWifi)throws Exception{
        var prefs=context.getSharedPreferences("mac",0);
        if(!prefs.getBoolean("phone",false))throw new IOException();
        String cert=prefs.getString("cert","");
        if(pairedCert!=null&&!pairedCert.equals(cert))throw new IOException();
        String token=prefs.getString("token","");
        if(testWifi==null){
            var reply=bluetooth(context,cert,token,wire);
            if(reply!=null)return reply;
        }
        try{
            String ip=testWifi!=null?testWifi:prefs.getString("ip","");
            return new Reply(wifi(context,ip,cert,token,wire),'W');
        }catch(Exception e){
            // A failed test must preserve ordinary delivery. Only the idempotent
            // pulse window can be retried. Never replay a strength set.
            if(testWifi!=null&&pairedCert!=null){
                var reply=bluetooth(context,cert,token,wire);
                if(reply!=null)return reply;
            }
            throw e;
        }
    }
    private static Reply bluetooth(Context context,String cert,String token,String wire)throws Exception{
        synchronized(PhoneRadio.class){
            var session=PhoneRadio.open(context,WatchPipe.REQUEST,cert,token,false);
            return session==null?null:new Reply(send(session.socket(),wire),'B');
        }
    }
    static void verifyWifi(Context context,String ip)throws Exception{
        var prefs=context.getSharedPreferences("mac",0);
        if(!prefs.getBoolean("phone",false))throw new IOException();
        wifi(context,ip,prefs.getString("cert",""),prefs.getString("token",""),null);
    }
    private static JSONObject wifi(Context context,String ip,String cert,String token,String wire)throws Exception{
        var cm=context.getSystemService(ConnectivityManager.class);
        var available=new CompletableFuture<Network>();
        var listener=new ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(Network network){available.complete(network);}
            @Override public void onUnavailable(){available.completeExceptionally(new IOException());}
        };
        cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),listener,10000);
        try{
            Network network=available.get(11,TimeUnit.SECONDS);
            try(var raw=network.getSocketFactory().createSocket()){
                raw.connect(new InetSocketAddress(ip,WifiLink.PORT),3500);
                raw.setSoTimeout(6000);
                return send(PhoneRadio.authenticate(raw,WifiLink.context(cert),token,false).socket(),wire);
            }
        }finally{cm.unregisterNetworkCallback(listener);}
    }
    private static JSONObject send(SSLSocket socket,String wire)throws Exception{
        try(socket){
            if(wire==null)return null;
            var out=socket.getOutputStream();
            var in=socket.getInputStream();
            out.write(wire.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            StringBuilder reply=new StringBuilder();
            for(int c;(c=in.read())!=-1 && reply.length()<1024;){
                if(c=='\n')return new JSONObject(reply.toString());
                reply.append((char)c);
            }
            throw new IOException();
        }
    }
}
