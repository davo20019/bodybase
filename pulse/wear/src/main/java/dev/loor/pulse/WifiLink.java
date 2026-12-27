package dev.loor.pulse;

import android.content.*;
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

/** Outgoing connection routed only over Wi-Fi. Bounded queues discard stale packets. */
final class WifiLink extends ConnectivityManager.NetworkCallback {
    static final int PORT = 18772;
    private final PulseService owner;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConnectivityManager cm;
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
    private void pulse(OutputStream out)throws IOException{
        String prefix="W "+owner.workoutId+" ";
        StringBuilder batch=new StringBuilder();
        long now=System.currentTimeMillis();
        for(long[] r;(r=readings.poll())!=null;){
            if(now-r[0]<5000)batch.append(prefix).append(r[0]).append(' ').append(r[1]).append((char)10);
        }
        if(batch.length()==0)batch.append(prefix).append("0 0\n");
        out.write(batch.toString().getBytes(StandardCharsets.US_ASCII));
    }
    boolean connected;
    boolean hasNetwork(){return network!=null;}
    boolean drained(){return drained(spool);}
    static boolean drained(File spool) {
        String[] files = spool.list((dir,name) -> name.endsWith(".gz") || name.endsWith(".spot"));
        return files != null && files.length == 0;
    }
    private boolean canProbe=true;
    volatile String status = "Joining Wi-Fi";

    WifiLink(PulseService owner) {
        this.owner = owner;
        spool = owner.getDir("outbox",Context.MODE_PRIVATE);
        cm = owner.getSystemService(ConnectivityManager.class);
        config = owner.getSharedPreferences("mac",Context.MODE_PRIVATE);
    }
    void open() {
        cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),this,main);
    }
    @Override public void onAvailable(Network net) {
        if (stopped) return;
        network = net;
        status = "Finding Mac";
        if(owner.night)emit(PulseService.now(),0,0);
    }
    @Override public void onLost(Network net) {
        if (!net.equals(network) || stopped) return;
        network = null;
        result(false,"Joining Wi-Fi");
        worker.execute(this::disconnect);
    }
    static SSLContext context(String cert) throws Exception {
        // Trust only this Mac's certificate, provisioned via the authenticated ADB channel.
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
        if (tls == null) tls = context(config.getString("cert",""));
        String ip = config.getString("ip","");
        Socket raw = net.getSocketFactory().createSocket();
        pending = raw;
        raw.connect(new InetSocketAddress(ip,PORT),3500);
        raw.setTcpNoDelay(true);
        raw.setSoTimeout(20000);
        socket = (SSLSocket)tls.getSocketFactory().createSocket(raw,"pulse.local",PORT,true);
        SSLParameters params = socket.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS");
        socket.setSSLParameters(params);
        socket.startHandshake();
        socket.getOutputStream().write((config.getString("token","")+"\n").getBytes(StandardCharsets.US_ASCII));
        if (socket.getInputStream().read()!=1) throw new IOException();
        SSLSocket current = socket;
        if(owner.syncOnly){
            current.setSoTimeout(65000);
            status="Connected to Mac";
        }else workerAck(current,net);
        main.post(() -> { if (net == network && current == socket) result(true, owner.syncOnly?status:"Wi-Fi linked"); });
    }

    // Do not stall live transmission waiting for a radio power-save interval.
    private void workerAck(SSLSocket current, Network net) {
        new Thread(() -> {
            try {
                InputStream stream = current.getInputStream();
                while (!stopped && current == socket) {
                    int code = stream.read();
                    if(code==4 && owner.workoutId!=null){
                        main.post(()->{if(!stopped && current==socket && PulseService.active==owner)owner.stopSession();});
                        return;
                    }
                    if (code != 1 && code != 2) throw new IOException();
                    worker.execute(() -> {
                        if (socket != current || stopped) return;
                        if (code == 2) {
                            File acknowledged=owner.night?batch.acknowledge():unconfirmed.pollFirst();
                            if(acknowledged==null)return;
                            acknowledged.delete(); // Failure simply retries a deduplicated part.
                            if(owner.night){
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
                    if (!stopped && current == socket && net == network) {
                        owner.connectionFailed();
                        result(false,"Retrying Mac");
                        worker.execute(() -> { if (current == socket) disconnect(); });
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
        status="Checking Mac receipt";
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
    private void sendPart(File file,byte[] bytes) throws IOException {
        OutputStream out=socket.getOutputStream();
        out.write(UploadWindow.header(file,bytes.length));
        if(owner.syncOnly){
            for(int i=0;i<bytes.length;i+=8192){
                if(stopped)return;
                status="Sending "+(100*i/bytes.length)+"%";
                out.write(bytes,i,Math.min(8192,bytes.length-i));
            }
            out.flush();
            status="Awaiting Mac receipt";
            if(socket.getInputStream().read()!=2)throw new IOException();
            Files.delete(file.toPath());
        }else out.write(bytes);
    }
    private void upload() throws Exception {
        if(owner.night && !owner.syncOnly){
            if(!batch.load(spool))return;
            batch.sendReady(socket.getOutputStream(),()->stopped);
            if(batch.empty())checkComplete();
            return;
        }
        if (unconfirmed.size() >= 6) return;
        File[] queued = spool.listFiles((dir,name) -> name.endsWith(".gz") || name.endsWith(".spot"));
        if (queued == null) return;
        Arrays.sort(queued);
        for (File file : queued) {
            if (unconfirmed.size() >= 6 || stopped) break;
            if (unconfirmed.contains(file)) continue;
            byte[] bytes = Files.readAllBytes(file.toPath());
            if(owner.syncOnly && stored(file,bytes)){
                Files.delete(file.toPath());
                continue;
            }
            sendPart(file,bytes);
            if(!owner.syncOnly)unconfirmed.addLast(file);
        }
        if(owner.syncOnly)checkComplete();
    }
    private void checkComplete(){
        main.post(()->{if(!stopped)owner.batchComplete();});
    }
    private void result(boolean ok,String note) {
        if (stopped) return;
        connected = ok;
        status = note;
        owner.refresh();
        if (ok && owner.workoutId==null) owner.delivered();
    }
    void emit(long t, int bpm, long events) {
        Network net = network;
        if (net == null || stopped || !sending.compareAndSet(false,true)) return;
        int screen = owner.night ? 0 : owner.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getState();
        worker.execute(() -> {
            try {
                if (t < retry || stopped) return;
                if (socket == null) connect(net);
                if (net != network || stopped || (!owner.night && PulseService.now()-t > 2000)) return;
                if(owner.night) { upload(); return; }
                if(owner.workoutId!=null){pulse(socket.getOutputStream());return;}
                String data = t + " " + screen + " " + events + " " + bpm + "\n";
                socket.getOutputStream().write(data.getBytes(StandardCharsets.US_ASCII));
                if (owner.collect) upload();
            } catch (Exception e) {
                disconnect();
                retry = PulseService.now()+2000;
                main.post(() -> {
                    if(stopped)return;
                    owner.connectionFailed();
                    result(false,e instanceof SSLException ? "Check pairing" : "Retrying Mac");
                });
            } finally {
                sending.set(false);
                if (stopped) disconnect();
            }
        });
    }
    private void disconnect() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        try { if (pending != null) pending.close(); } catch (IOException ignored) {}
        unconfirmed.clear();
        batch.reset();
        socket = null;
        pending = null;
    }
    void close() {
        stopped = true;
        try { cm.unregisterNetworkCallback(this); } catch (RuntimeException ignored) {}
        Socket cancel = pending;
        if (cancel != null) new Thread(() -> {
            try { cancel.close(); } catch (IOException ignored) {}
        }).start();
        worker.execute(this::disconnect);
        worker.shutdown();
    }
}
