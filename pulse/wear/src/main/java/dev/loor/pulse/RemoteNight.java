package dev.loor.pulse;
import android.app.Activity;
import android.content.*;
import android.os.*;
import android.content.pm.PackageManager;
import android.widget.Toast;
public final class RemoteNight extends Activity {
    @Override protected void onResume(){
        super.onResume();
        SharedPreferences config=getSharedPreferences("mac",0);
        String[] command=NightCommand.verify(getIntent().getDataString(),config.getString("token",null),
            System.currentTimeMillis(),config.getLong("lastNightCommand",0));
        if(command==null || !config.edit().putLong("lastNightCommand",Long.parseLong(command[3])).commit()){finish();return;}
        PulseService active=PulseService.active;
        if(command[1].equals("wake")){
            if(active!=null)active.phoneAwake();
            finish();return;
        }
        if(command[1].equals("stop")){
            if(active!=null && active.night && !active.closing && command[2].equals(active.remoteId))active.stopSession();
            finish();return;
        }
        String permission=Build.VERSION.SDK_INT>=36?"android.permission.health.READ_HEART_RATE":"android.permission.BODY_SENSORS";
        int level=getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        try{
            if(active!=null)warn("Already active · check watch");
            else if(checkSelfPermission(permission)!=PackageManager.PERMISSION_GRANTED)warn("Start Night on watch to allow heart rate");
            else if(level>=0 && level<=15)warn("Charge watch first");
            else if(getDir("outbox",0).getUsableSpace()<100*1024*1024L)warn("Check watch storage");
            else if(command[1].equals("check")){
                if(!OpticalTrial.allowed(this))warn("Wear watch and allow optical access");
                else if(Math.abs(System.currentTimeMillis()-Long.parseLong(command[3]))>12000)warn("Request expired · check clocks");
                else startForegroundService(new Intent(this,PulseService.class).putExtra("remote",command[2])
                    .putExtra("wifi",true).putExtra("record",true).putExtra("night",true)
                    .putExtra("opticalTrial",true).putExtra("validation",true));
            }
            else startForegroundService(new Intent(this,PulseService.class).putExtra("remote",command[2])
                .putExtra("wifi",true).putExtra("record",true).putExtra("night",true));
        }catch(RuntimeException ex){warn("Start Night on watch");}
        startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }
    private void warn(String text){Toast.makeText(this,text,Toast.LENGTH_LONG).show();}
}
