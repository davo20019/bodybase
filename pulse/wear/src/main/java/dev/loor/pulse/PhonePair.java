package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.net.*;
import javax.net.ssl.SSLSocket;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.Map;
import dev.loor.brand.WatchInvitation;

/** User-started pairing. Verify the receiver before changing destinations. Require explicit consent to move saved recordings. */
public final class PhonePair extends Activity {
    private static String invitation;
    private static long expires;
    private ConnectivityManager.NetworkCallback callback;
    private String displayed;
    private TextView timer;
    private final Runnable countdown=new Runnable(){
        @Override public void run(){
            if(isFinishing()||isDestroyed()||invitation!=displayed)return;
            long seconds=(expires-SystemClock.elapsedRealtime()+999)/1000;
            if(seconds>0){
                timer.setText(String.format(java.util.Locale.US,"%d:%02d left",seconds/60,seconds%60));
                timer.postDelayed(this,1000);
                return;
            }
            invitation=null;
            recovery("Code expired","Open Scan watch code on your phone.");
        }
    };

    private TextView caption(LinearLayout screen,String words,int tone){
        var text=new TextView(this);
        text.setText(words);
        text.setTextColor(tone);
        text.setTypeface(Look.face(this,true));
        text.setTextSize(13);
        text.setGravity(Gravity.CENTER);
        text.setIncludeFontPadding(false);
        var params=new LinearLayout.LayoutParams(-2,-2);
        params.topMargin=params.bottomMargin=Look.dp(this,4);
        screen.addView(text,params);
        return text;
    }

    /** Paint whole modules, including the standard four-module quiet zone, at device pixel scale. */
    private final class PairCode extends View {
        private final BitMatrix modules;
        private final Paint paint=new Paint();
        private final boolean round=getResources().getConfiguration().isScreenRound();

        PairCode(BitMatrix modules){
            super(PhonePair.this);
            this.modules=modules;
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            setContentDescription("Scan with BodyReadout on your phone");
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int bound=Math.min(MeasureSpec.getSize(widthSpec),MeasureSpec.getSize(heightSpec));
            int side=Math.round(bound*(round?.67f:.78f));
            side=side/modules.getWidth()*modules.getWidth();
            setMeasuredDimension(side,side);
        }
        @Override protected void onDraw(Canvas canvas){
            canvas.drawColor(Color.WHITE);
            paint.setColor(Color.BLACK);
            int step=getWidth()/modules.getWidth();
            for(int y=0;y<modules.getHeight();y++){
                for(int x=0;x<modules.getWidth();x++){
                    if(modules.get(x,y))canvas.drawRect(x*step,y*step,(x+1)*step,(y+1)*step,paint);
                }
            }
        }
    }
    static boolean idle(Context context){
        return WatchApp.ready.isDone()&&PulseService.active==null&&!DirectActivity.busy;
    }
    private boolean same(String[] parts){
        var prefs=getSharedPreferences("mac",0);
        return prefs.getBoolean("phone",false)&&parts[2].equals(prefs.getString("token",""))
            &&parts[1].equals(prefs.getString("cert",""));
    }
    private PhoneHandoff handoff(String[] parts){
        var prefs=getSharedPreferences("mac",0);
        return PhoneHandoff.choose(prefs.contains("token"),prefs.getBoolean("phone",false),
                same(parts),WifiLink.drained(getDir("outbox",0)));
    }
    private boolean allowed(String[] parts,PhoneHandoff confirmed){
        return confirmed!=PhoneHandoff.WAIT && idle(this) && SystemClock.elapsedRealtime()<expires
                && handoff(parts)==confirmed;
    }
    private void connect(String[] parts,PhoneHandoff confirmed){
        if(!allowed(parts,confirmed)){fail();return;}
        var menu=new Look.Menu(this);
        menu.fixed();
        menu.title("Verifying phone");
        menu.body("Connecting over Wi-Fi…");
        menu.button("Cancel",false,this::finish);
        setContentView(menu.scroll);
        var manager=getSystemService(ConnectivityManager.class);
        var checking=new AtomicBoolean();
        callback=new ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(Network net){
                if(!checking.compareAndSet(false,true))return;
                new Thread(()->{
                    try(var raw=net.getSocketFactory().createSocket()){
                        raw.connect(new InetSocketAddress(parts[0],18772),4000);
                        raw.setSoTimeout(6000);
                        try(var socket=(SSLSocket)WifiLink.context(parts[1]).getSocketFactory()
                                .createSocket(raw,"pulse.local",18772,true)){
                            var params=socket.getSSLParameters();
                            params.setEndpointIdentificationAlgorithm("HTTPS");
                            socket.setSSLParameters(params);
                            socket.startHandshake();
                            socket.getOutputStream().write((parts[2]+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                            if(socket.getInputStream().read()!=1)throw new java.io.IOException();
                        }
                        runOnUiThread(()->{
                            if(isFinishing()||isDestroyed()||callback==null)return;
                            if(!allowed(parts,confirmed)||!getSharedPreferences("mac",0).edit().putString("ip",parts[0])
                                .putString("cert",parts[1]).putString("token",parts[2]).putBoolean("phone",true).commit()){
                                fail();return;
                            }
                            SetupActivity.cancelDesktop();
                            PulseService.result=new PulseService.Result(PulseService.Outcome.CONNECTED,"Phone connected");
                            if(confirmed==PhoneHandoff.MOVE_SAVED){
                                try{
                                    startForegroundService(new Intent(PhonePair.this,PulseService.class).setAction("SYNC_ONLY"));
                                }catch(RuntimeException e){
                                    PulseService.result=new PulseService.Result(PulseService.Outcome.PENDING,"Sync pending");
                                }
                            }
                            startActivity(new Intent(PhonePair.this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                            finish();
                        });
                    }catch(Exception e){runOnUiThread(PhonePair.this::unreachable);}
                }).start();
            }
            @Override public void onUnavailable(){runOnUiThread(PhonePair.this::unreachable);}
        };
        try{manager.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),callback,15000);}
        catch(RuntimeException e){unreachable();}
    }
    private void unreachable(){
        if(isFinishing()||isDestroyed())return;
        stopChecking();
        recovery("Phone unreachable","Check Wi-Fi and the phone receiver. Your pairing is unchanged.");
    }
    private void fail(){
        if(isFinishing()||isDestroyed())return;
        stopChecking();
        if(!WatchApp.ready.isDone())recovery("Starting up","Try again in a moment.");
        else if(!idle(this))recovery("Recording active","Finish recording before pairing.");
        else if(expires>0&&SystemClock.elapsedRealtime()>=expires)recovery("Code expired","Scan a new code.");
        else if(!WifiLink.drained(getDir("outbox",0)))recovery("Sync pending","Sync to the current receiver first.");
        else recovery("Couldn’t verify phone","Scan a new code.");
    }
    private void recovery(String title,String detail){
        if(timer!=null)timer.removeCallbacks(countdown);
        if(invitation==displayed)invitation=null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        var menu=new Look.Menu(this);
        menu.fixed();
        menu.alert(title);menu.body(detail);
        menu.pair("New code",()->{
            setIntent(new Intent(this,PhonePair.class));
            recreate();
        },"Cancel",this::finish);
        setContentView(menu.scroll);
    }
    private void stopChecking(){
        if(callback==null)return;
        try{getSystemService(ConnectivityManager.class).unregisterNetworkCallback(callback);}
        catch(RuntimeException ignored){}
        callback=null;
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(!idle(this)){fail();return;}
        if(getIntent().getData()!=null){accept();return;}
        try{
            displayed=invitation=WatchInvitation.create();
            expires=SystemClock.elapsedRealtime()+120000;
            var matrix=new QRCodeWriter().encode(invitation,BarcodeFormat.QR_CODE,0,0,Map.of(EncodeHintType.MARGIN,4));
            var screen=new LinearLayout(this);
            screen.setOrientation(LinearLayout.VERTICAL);
            screen.setGravity(Gravity.CENTER);
            screen.setBackgroundColor(Color.BLACK);
            caption(screen,"Scan with phone",Look.INK);
            screen.addView(new PairCode(matrix),new LinearLayout.LayoutParams(-2,-2));
            timer=caption(screen,"2:00 left",Look.SOFT);
            setContentView(screen);
            timer.post(countdown);
        }catch(Exception e){fail();}
    }
    private void accept(){
        try{
            var uri=getIntent().getData();
            if(!"pair-v1".equals(uri.getHost())||invitation==null||SystemClock.elapsedRealtime()>=expires){recovery("Code expired","Scan a new code.");return;}
            String[] parts=WatchInvitation.open(invitation,uri.getLastPathSegment()).split("\n",-1);
            invitation=null;
            if(parts.length!=3||!parts[2].matches("[0-9a-f]{64}")||!android.util.Patterns.IP_ADDRESS.matcher(parts[0]).matches()
                ||!java.net.InetAddress.getByName(parts[0]).isSiteLocalAddress())throw new IllegalArgumentException();
            WifiLink.context(parts[1]);
            PhoneHandoff choice=handoff(parts);
            if(!allowed(parts,choice)){fail();return;}
            boolean move=choice==PhoneHandoff.MOVE_SAVED;
            boolean switching=getSharedPreferences("mac",0).contains("token")&&!same(parts);
            var menu=new Look.Menu(this);
            menu.title(move?"Switch to phone?":switching?"Switch receiver?":"Use this phone?");
            menu.card(parts[0],move?"Unsent + future recordings":"Future recordings",Look.GLASS);
            if(switching)menu.body("The previous receiver keeps its copies.");
            menu.body("Via Bluetooth or Wi-Fi");
            menu.button(move?"Switch and send":"Connect",true,()->connect(parts,choice));
            menu.button("Cancel",false,this::finish);
            setContentView(menu.scroll);
        }catch(Exception e){fail();}
    }
    @Override protected void onDestroy(){
        if(timer!=null)timer.removeCallbacks(countdown);
        if(invitation==displayed)invitation=null;
        stopChecking();
        super.onDestroy();
    }
}
