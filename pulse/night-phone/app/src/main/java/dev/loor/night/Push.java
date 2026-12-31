package dev.loor.night;
import android.content.*;
import android.net.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import javax.net.ssl.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class Push {
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    static final AtomicBoolean busy=new AtomicBoolean();
    static volatile String status="Ready";
    static volatile long synced;
    static File out(Context c){return c.getDir("queue",0);}
    static SSLContext context(String cert) throws Exception {
        // Trust only this Mac's certificate, scanned in person by the user.
        KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
        roots.load(null);
        roots.setCertificateEntry("receiver",CertificateFactory.getInstance("X.509").generateCertificate(
            new ByteArrayInputStream(Base64.getDecoder().decode(cert))));
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(roots);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null,trust.getTrustManagers(),null);
        return context;
    }
    static void save(Context c, String data) throws IOException {
        File root=out(c);
        if(root.getUsableSpace()<20000000) throw new IOException();
        String name=System.currentTimeMillis()+"-"+UUID.randomUUID();
        File temp=new File(root,name+".tmp");
        try(FileOutputStream f=new FileOutputStream(temp)){
            f.write(data.getBytes(StandardCharsets.UTF_8));
            f.getFD().sync();
        }
        Files.move(temp.toPath(),new File(root,name+".json").toPath(),StandardCopyOption.ATOMIC_MOVE);
        sync(c);
    }
    // Keep the companion token private to desktop mode. A local mirror needs its own consent.
    static SharedPreferences peer(Context c){
        return c.getSharedPreferences(PhoneHost.LOCAL&&!BuildConfig.APPLICATION_ID.endsWith(".preview")
            ?"desktop-copies":"mac",0);
    }
    static void pair(Context c,String code,String descriptor) throws Exception {
        ReceiverCode receiver=ReceiverCode.parse(descriptor);
        String host=receiver.host(),cert=receiver.cert();
        if(peer(c).contains("token"))throw new IOException();
        try(Socket raw=new Socket()){
            raw.connect(new InetSocketAddress(host,18773),3500);raw.setSoTimeout(6000);
            try(SSLSocket s=(SSLSocket)context(cert).getSocketFactory().createSocket(raw,"pulse.local",18773,true)){
                SSLParameters p=s.getSSLParameters();p.setEndpointIdentificationAlgorithm("HTTPS");s.setSSLParameters(p);s.startHandshake();
                s.getOutputStream().write(("PAIR "+code+"\n").getBytes(StandardCharsets.US_ASCII));
                String t=new BufferedReader(new InputStreamReader(s.getInputStream())).readLine();
                if(t==null || !t.matches("[a-f0-9]{64}"))throw new IOException();
                if(!peer(c).edit().putString("ip",host).putString("cert",cert).putString("token",t).commit())throw new IOException();
            }
        }
    }
    static void sync(Context ctx){
        if(!busy.compareAndSet(false,true))return;
        Context c=ctx.getApplicationContext();
        worker.execute(()->{
            try{
                File[] files=out(c).listFiles((d,n)->n.endsWith(".json"));
                if(files==null||files.length==0)return;
                Arrays.sort(files);
                if(PhoneHost.LOCAL){
                    for(File file:files){
                        PhoneHost.call(c,"save",new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
                        Files.delete(file.toPath());
                        synced=System.currentTimeMillis();
                        status="Saved on phone";
                    }
                    return;
                }
                connected(c,(s,os)->{
                        for(File file:files){
                            os.write(Files.readAllBytes(file.toPath()));
                            os.write(10);os.flush();
                            if(s.getInputStream().read()!=2)throw new IOException();
                            Files.delete(file.toPath());
                            synced=System.currentTimeMillis();
                            status="Saved on Mac";
                        }
                });
            }catch(Exception e){status=PhoneHost.LOCAL?"Queued · check local storage":"Queued · check home Wi-Fi";}
            finally{busy.set(false);}
        });
    }

    interface Transfer {void write(SSLSocket socket,OutputStream out)throws Exception;}
    static void connected(Context c,Transfer transfer)throws Exception {
        connected(c,18773,"",transfer);
    }
    static void connected(Context c,int port,String prefix,Transfer transfer)throws Exception {
                SharedPreferences p=peer(c);
                ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
                Network net=cm.getActiveNetwork();
                NetworkCapabilities caps=cm.getNetworkCapabilities(net);
                if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))throw new IOException();
                try(Socket raw=net.getSocketFactory().createSocket()){
                    raw.connect(new InetSocketAddress(p.getString("ip",""),port),3500);
                    raw.setSoTimeout(7000);
                    try(SSLSocket s=(SSLSocket)context(p.getString("cert","")).getSocketFactory().createSocket(raw,"pulse.local",port,true)){
                        SSLParameters params=s.getSSLParameters();
                        params.setEndpointIdentificationAlgorithm("HTTPS");
                        s.setSSLParameters(params);
                        s.startHandshake();
                        OutputStream os=s.getOutputStream();
                        os.write((prefix+p.getString("token","")+"\n").getBytes(StandardCharsets.US_ASCII));
                        if(s.getInputStream().read()!=1)throw new IOException();
                        transfer.write(s,os);
                    }
                }
    }
    private static String exchange(SSLSocket socket,OutputStream out,String action)throws Exception {
        out.write((new org.json.JSONObject().put("watch",action).toString()+"\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String response=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII)).readLine();
        if(response==null||!response.startsWith("workoutpulse://night-v1/"+action+"/"))throw new IOException();
        return response;
    }
    static String command(Context c,String action)throws Exception {
        if(PhoneHost.LOCAL)return PhoneHost.call(c,"command",action);
        String[] result={null};
        connected(c,(socket,out)->result[0]=exchange(socket,out,action));
        return result[0];
    }
    static CheckClock checkTicket(Context c,String key)throws Exception {
        String action="check/"+key;
        if(PhoneHost.LOCAL){
            long before=android.os.SystemClock.elapsedRealtime();
            return new CheckClock(action,command(c,action),before,android.os.SystemClock.elapsedRealtime());
        }
        CheckClock[] result={null};
        connected(c,(socket,out)->{
            long before=android.os.SystemClock.elapsedRealtime();
            String response=exchange(socket,out,action);
            result[0]=new CheckClock(action,response,before,android.os.SystemClock.elapsedRealtime());
        });
        return result[0];
    }
    static void sendPreview(Context c,byte[] bytes)throws Exception {
        if(bytes.length>6000000)throw new IOException();
        if(PhoneHost.LOCAL){PhoneHost.call(c,"save",new String(bytes,StandardCharsets.UTF_8));return;}
        connected(c,(socket,out)->{
            out.write(bytes);out.write(10);out.flush();
            if(socket.getInputStream().read()!=2)throw new IOException();
        });
    }
}
