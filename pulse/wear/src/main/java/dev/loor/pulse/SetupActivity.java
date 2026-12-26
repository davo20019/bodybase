package dev.loor.pulse;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** ADB shell only. Paired Mac provisions the TLS certificate and receiver token
 * through a temporary loopback tunnel. Credentials are never put in the APK or argv. */
public final class SetupActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(getIntent().getBooleanExtra("syncSaved",false)){
            if(PulseService.active==null&&!DirectActivity.busy&&NightSchedule.paired(this))
                startForegroundService(new android.content.Intent(this,PulseService.class).setAction("SYNC_ONLY"));
            finish();return;
        }
        if(getIntent().getBooleanExtra("opticalTrial",false)){
            if(PulseService.active==null&&!DirectActivity.busy&&OpticalTrial.allowed(this))OpticalTrial.start(this);
            finish();return;
        }
        if(getIntent().getBooleanExtra("scheduleNight",false)){
            if(PulseService.active==null&&!DirectActivity.busy){
                NightSchedule.configure(this,true);
                startActivity(new android.content.Intent(this,NightSettings.class));
            }
            finish();return;
        }
        // Only the paired ADB shell can arm a one-time screen-off measurement.
        if(getIntent().getBooleanExtra("measureNight",false)){
            if(PulseService.active==null){
                var prefs=getSharedPreferences("night",0).edit().putBoolean("measure",true);
                if(getIntent().hasExtra("ibi"))prefs.putBoolean("ibi",getIntent().getBooleanExtra("ibi",false));
                prefs.commit();
            }
            finish();
            return;
        }
        final int port = getIntent().getIntExtra("port", 0);
        new Thread(() -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 4000);
                socket.setSoTimeout(4000);
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII));
                String ip = in.readLine(), cert = in.readLine(), token = in.readLine();
                if (token == null || !token.matches("[a-f0-9]{64}") || !InetAddress.getByName(ip).isSiteLocalAddress())
                    throw new IOException();
                WifiLink.context(cert);
                if (!getSharedPreferences("mac",MODE_PRIVATE).edit().putString("ip",ip)
                     .putString("cert",cert).putString("token",token).commit()) throw new IOException();
                socket.getOutputStream().write(1);
                runOnUiThread(() -> {
                    startActivity(new android.content.Intent(this,MainActivity.class)
                       .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
                    finish();
                });
            } catch (Exception e) {
                runOnUiThread(() -> { Toast.makeText(this,"Setup failed",Toast.LENGTH_SHORT).show(); finish(); });
            }
        }).start();
    }
}
