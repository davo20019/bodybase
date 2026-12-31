package dev.loor.pulse;

import android.content.*;
import dev.loor.brand.WatchPipe;
import android.hardware.display.DisplayManager;
import android.net.*;
import android.os.*;
import android.view.Display;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateFactory;
import javax.net.ssl.*;
import java.util.*;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Authenticated watch stream over Bluetooth or explicitly requested Wi-Fi. Bounded queues discard stale packets. */
final class WifiLink extends ConnectivityManager.NetworkCallback {
    static final int PORT = 18772;
    private final PulseService owner;
    private final boolean night,syncOnly;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConnectivityManager cm;
    private final Context app;
    private final boolean phone;
    private volatile boolean bluetooth,requested;
    private long nextRadio;
    String transport(){return bluetooth?"Bluetooth":"Wi-Fi";}
    private final SharedPreferences config;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean sending = new AtomicBoolean();
    private volatile Network network;
    private volatile boolean stopped;
    private volatile Socket pending;
    private volatile SSLSocket socket;
    private final File spool;
    private final Deque<File> unconfirmed = new ArrayDeque<>();
    private final UploadWindow batch=new UploadWindow();
    private SSLContext tls;
    private long retry;
    private final BlockingQueue<long[]> readings=new ArrayBlockingQueue<>(32);
    void reading(long at,int bpm){
        if(!readings.offer(new long[]{at,bpm})){
            readings.poll();
            readings.offer(new long[]{at,bpm});
        }
    }
    private long receiverOffset;
    private void pulse(OutputStream out)throws IOException{
        String prefix="W "+owner.workoutId+" ";
        StringBuilder batch=new StringBuilder();
        long now=System.currentTimeMillis();
        for(long[] r;(r=readings.poll())!=null;){
            if(now>=r[0]&&now-r[0]<5000)batch.append(prefix).append(r[0]+receiverOffset).append(' ').append(r[1]).append((char)10);
        }
        if(batch.length()==0)batch.append(prefix).append("0 0\n");
        out.write(batch.toString().getBytes(StandardCharsets.US_ASCII));
    }
    boolean connected;
    boolean hasNetwork(){return bluetooth||network!=null;}
    boolean drained(){return drained(spool);}
    static boolean drained(File spool) {
        File[] files = spool.listFiles(NightBlock::queued);
        return files != null && files.length == 0;
    }
    private boolean canProbe=true;
    volatile String status = "Joining Wi-Fi";

    WifiLink(PulseService owner){this(owner,owner);}
    WifiLink(RecoveryJob job){this(job,null);}
    private WifiLink(Context context,PulseService owner){
        this.owner=owner;
        app=context.getApplicationContext();
        phone=Look.toPhone(app);
        night=owner==null||owner.night;
        syncOnly=owner==null||owner.syncOnly;
        spool=context.getDir("outbox",Context.MODE_PRIVATE);
        cm=context.getSystemService(ConnectivityManager.class);
        config=context.getSharedPreferences("mac",Context.MODE_PRIVATE);
    }
    private String target(){return config.getBoolean("phone",false)?"phone":"computer";}
    void open() {
        if(phone&&PhoneRadio.permitted(app)){
            status="Finding phone";
            if(night)emit(PulseService.now(),0,0);
        }else requestWifi();
    }
    private void requestWifi(){
        if(stopped||requested)return;
        cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),this,main);
        requested=true;
    }
    @Override public void onAvailable(Network net) {
        if (stopped||!requested) return;
        if(bluetooth){network=net;return;}
        if(network!=null && !net.equals(network) && owner!=null && owner.dropCheckpoint(this))return;
        network = net;
        status = "Finding "+target();
        if(night)emit(PulseService.now(),0,0);
    }
    @Override public void onLost(Network net) {
        if (!net.equals(network) || stopped) return;
        network = null;
        if(bluetooth)return;
        if(owner!=null && owner.dropCheckpoint(this))return;
        result(false,"Joining Wi-Fi");
        worker.execute(this::disconnect);
    }
    static SSLContext context(String cert) throws Exception {
        // Trust only the certificate provisioned for the paired destination.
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
    private void connect(Network net) throws Exception {
        String cert=config.getString("cert",""),token=config.getString("token","");
        boolean workout=!syncOnly&&owner.workoutId!=null;
        PhoneRadio.Session session=null;
        if(phone&&PulseService.now()>=nextRadio){
            session=PhoneRadio.open(app,WatchPipe.STREAM,cert,token,workout);
            if(session==null){
                nextRadio=PulseService.now()+12000;
                main.post(()->{try{requestWifi();}catch(RuntimeException ignored){}});
            }
        }
        bluetooth=session!=null;
        if(bluetooth){
            pending=session.socket();
            main.post(()->{
                if(!stopped&&bluetooth&&requested){
                    try{cm.unregisterNetworkCallback(this);}catch(RuntimeException ignored){}
                    requested=false;
                    network=null;
                }
            });
        }else{
            if(net==null)return;
            if(tls==null)tls=context(cert);
            Socket raw=net.getSocketFactory().createSocket();
            pending=raw;
            if(stopped||net!=network)throw new IOException();
            raw.connect(new InetSocketAddress(config.getString("ip",""),PORT),3500);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(20000);
            session=PhoneRadio.authenticate(raw,tls,token,workout,night);
        }
        socket=session.socket();
        if(stopped||(!bluetooth&&net!=network))throw new IOException();
        socket.setSoTimeout(syncOnly?65000:20000);
        if(owner!=null && owner.stats!=null)owner.stats.link(bluetooth,compact());
        receiverOffset=session.offset();
        SSLSocket current=socket;
        if(syncOnly)status="Connected to "+target()+" · "+transport();
        else workerAck(current);
        main.post(()->{if(current==socket)result(true,syncOnly?status:transport()+" linked");});
    }

    // Do not stall live transmission waiting for a radio power-save interval.
    private void workerAck(SSLSocket current) {
        new Thread(() -> {
            try {
                InputStream stream = current.getInputStream();
                while (!stopped && current == socket) {
                    int code = stream.read();
                    if(code==7 && owner.workoutId!=null && WorkoutScreen.PROTOCOL.equals(current.getApplicationProtocol())){
                        var screen=WorkoutScreen.read(stream,PulseService.now());
                        if(screen!=null)main.post(()->{
                            if(!stopped && current==socket && PulseService.active==owner)owner.displayWorkout(screen);
                        });
                        continue;
                    }
                    if(code==4 && owner.workoutId!=null){
                        main.post(()->{if(!stopped && current==socket && PulseService.active==owner)owner.workoutEnded();});
                        return;
                    }
                    if (code != 1 && code != 2) throw new IOException();
                    worker.execute(() -> {
                        if (socket != current || stopped) return;
                        if (code == 2) {
                            File acknowledged=night?batch.acknowledge():unconfirmed.pollFirst();
                            if(acknowledged==null)return;
                            try{NightRecovery.acknowledged(acknowledged);}
                            catch(IOException ignored){ /* Keep the part for a deduplicated retry. */ }
                            if(night){
                                boolean last=batch.empty(), refill=batch.more();
                                main.post(()->{
                                    if(!stopped && (last || current==socket))owner.batchAcknowledged(last,refill);
                                });
                            }
                        } else if (code == 1) {
                            main.post(() -> { if (!stopped && current == socket) owner.delivered(); });
                        }
                    });
                }
            } catch (IOException | RejectedExecutionException ex) {
                try { current.close(); } catch (IOException ignored) {}
                if (!stopped) main.post(() -> {
                    if (!stopped && current == socket) {
                        result(false,"Retrying "+target());
                        worker.execute(() -> { if (current == socket) disconnect(); });
                        owner.connectionFailed(this);
                    }
                });
            }
        },"Pulse acknowledgments").start();
    }

    // SYNC_ONLY owns both directions on this worker, with one outstanding
    // receipt at a time. Workout and Night retain their asynchronous protocol.
    private boolean stored(File file,byte[] bytes) throws Exception {
        String[] fields=file.getName().split("_");
        if(!canProbe||fields.length!=3||!fields[2].equals("0000000.gz")||
                !fields[1].matches("[0-9a-f-]{36}"))return false;
        status="Syncing";
        StringBuilder digest=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes)){
            digest.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        }
        canProbe=false; // A legacy receiver closes here. Next connection uploads normally.
        socket.getOutputStream().write(("Q "+fields[1]+" "+digest+"\n").getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        int receipt=socket.getInputStream().read();
        if(receipt!=2&&receipt!=3)throw new IOException();
        canProbe=true;
        return receipt==2;
    }
    private boolean compact(){
        return night && NightBlock.PROTOCOL.equals(socket.getApplicationProtocol());
    }
    private void sendPart(File file,byte[] bytes) throws IOException {
        OutputStream out=socket.getOutputStream();
        out.write(UploadWindow.header(file,bytes.length,compact()));
        if(syncOnly){
            for(int i=0;i<bytes.length;i+=8192){
                if(stopped)return;
                status="Sending "+(100*i/bytes.length)+"%";
                out.write(bytes,i,Math.min(8192,bytes.length-i));
            }
            out.flush();
            status="Syncing";
            if(socket.getInputStream().read()!=2)throw new IOException();
            NightRecovery.acknowledged(file);
        }else out.write(bytes);
    }
    private void upload() throws Exception {
        Set<File> blocked=WatchApp.ready.get();
        if(night && !syncOnly){
            if(!batch.load(spool,blocked))return;
            batch.sendReady(socket.getOutputStream(),()->stopped,compact());
            if(batch.empty()&&blocked.isEmpty())checkComplete();
            return;
        }
        if (unconfirmed.size() >= 6) return;
        File[] queued = spool.listFiles(NightBlock::queued);
        if (queued == null) return;
        Arrays.sort(queued);
        for (File file : queued) {
            if (unconfirmed.size() >= 6 || stopped) break;
            if (blocked.contains(file)||unconfirmed.contains(file)) continue;
            byte[] bytes = NightBlock.payload(file,compact());
            if(syncOnly && stored(file,bytes)){
                Files.delete(file.toPath());
                continue;
            }
            sendPart(file,bytes);
            if(!syncOnly)unconfirmed.addLast(file);
        }
        if(syncOnly&&blocked.isEmpty())checkComplete();
    }
    private void checkComplete(){
        if(owner!=null)main.post(()->{if(!stopped)owner.batchComplete();});
    }
    private void result(boolean ok,String note) {
        if (stopped) return;
        connected = ok;
        status = note;
        if(owner==null)return;
        owner.refresh();
        if (ok && owner.workoutId==null) owner.delivered();
    }
    void emit(long t, int bpm, long events) {
        Network net = network;
        if ((!phone && net==null) || stopped || !sending.compareAndSet(false,true)) return;
        int screen = night ? 0 : owner.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getState();
        worker.execute(() -> {
            try {
                if (t < retry || stopped) return;
                if (socket == null) connect(net);
                if (socket==null || (!bluetooth && net != network) || stopped || (!night && PulseService.now()-t > 2000)) return;
                if(night) { upload(); return; }
                if(owner.workoutId!=null){pulse(socket.getOutputStream());return;}
                String data = t + " " + screen + " " + events + " " + bpm + "\n";
                socket.getOutputStream().write(data.getBytes(StandardCharsets.US_ASCII));
                if (owner.collect) upload();
            } catch (Exception e) {
                disconnect();
                retry = PulseService.now()+2000;
                main.post(() -> {
                    if(stopped)return;
                    result(false,e instanceof SSLException ? "Check pairing" : "Retrying "+target());
                    if(owner!=null)owner.connectionFailed(this);
                });
            } finally {
                sending.set(false);
                if (stopped) disconnect();
            }
        });
    }
    private void disconnect() {
        if(owner!=null && owner.stats!=null)owner.stats.disconnect();
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        try { if (pending != null) pending.close(); } catch (IOException ignored) {}
        unconfirmed.clear();
        batch.reset();
        socket = null;
        pending = null;
        bluetooth=false;
    }
    void close() {
        if(stopped)return;
        stopped = true;
        network = null;
        connected = false;
        try { if(requested)cm.unregisterNetworkCallback(this); } catch (RuntimeException ignored) {}
        cancelSocket(pending);
        worker.execute(this::disconnect);
        worker.shutdown();
    }
    static void cancelSocket(Socket cancel) {
        if (cancel != null) new Thread(() -> {
            try { cancel.close(); } catch (IOException ignored) {}
        },"Cancel Wi-Fi socket").start();
    }
}
