package dev.loor.pulse;

import android.app.*;
import android.content.*;
import android.os.*;

/** Only the paired phone can request a foreground ECG. No cuff values in the URI. */
public final class RemoteEcg extends Activity {
    static final int NOTICE=8622;
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        try{
            var prefs=getSharedPreferences("mac",0);
            if(!Look.toPhone(this))return;
            String[] request=NightCommand.verifyInvestigation(getIntent().getDataString(),prefs.getString("token",null),
                    System.currentTimeMillis(),prefs.getLong("lastCuffSession",0));
            if(request!=null){
                if(!prefs.edit().putLong("lastCuffSession",Long.parseLong(request[3])).commit())return;
                CuffCapture.dispatch(this,request[1],request[2]);
                return;
            }
            if(!BuildConfig.HAS_SAMSUNG)return;
            long now=System.currentTimeMillis();
            String[] command=NightCommand.verifyCuff(getIntent().getDataString(),prefs.getString("token",null),
                now,prefs.getLong("lastEcgRequest",0));
            if(command==null)return;
            long issued=Long.parseLong(command[3]);
            if(!prefs.edit().putLong("lastEcgRequest",issued).commit())return;
            boolean test=command[1].equals("test");
            Intent capture=new Intent(this,DirectActivity.class).putExtra("ecg",true)
                .putExtra("cuffId",command[2]).putExtra("issued",issued).putExtra("test",test)
                .addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            if(!DirectActivity.busy&&PulseService.active==null)try{
                getSystemService(VibratorManager.class).getDefaultVibrator()
                    .vibrate(VibrationEffect.createWaveform(new long[]{0,160,110,220},-1));
            }catch(RuntimeException ignored){}
            try{
                var manager=getSystemService(NotificationManager.class);
                manager.createNotificationChannel(new NotificationChannel("cuff_ecg","Watch ECG prompts",
                    NotificationManager.IMPORTANCE_LOW));
                var tap=PendingIntent.getActivity(this,NOTICE,capture,
                    PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE);
                manager.notify(NOTICE,new Notification.Builder(this,"cuff_ecg")
                    .setSmallIcon(R.drawable.status_mark).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentTitle(test?"BodyReadout test":"Cuff flag · ECG?")
                    .setContentText(test?"Test finger contact":"Open ECG")
                    .setContentIntent(tap).setLocalOnly(true).setAutoCancel(true)
                    .setTimeoutAfter(120000-(now-issued)).build());
            }catch(RuntimeException ignored){}
            if(!test&&CuffCapture.defer(capture))return;
            if(PulseService.active==null&&!DirectActivity.busy&&!getSystemService(KeyguardManager.class).isDeviceLocked()){
                try{startActivity(capture);}catch(RuntimeException blocked){ /* Leave the notification available. */ }
            }
        }finally{finish();}
    }
}
