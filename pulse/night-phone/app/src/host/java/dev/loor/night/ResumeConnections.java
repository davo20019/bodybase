package dev.loor.night;

import android.content.*;
import android.provider.Settings;
import java.io.File;

/** Continue explicitly enabled sessions across an APK replacement within the same boot. */
public final class ResumeConnections extends BroadcastReceiver {
    private static final String RESTORE="dev.loor.night.RESUME_AFTER_UPDATE";

    private static SharedPreferences state(Context c,Class<?> service){
        return c.getSharedPreferences("update-"+service.getSimpleName(),Context.MODE_PRIVATE);
    }
    private static int boot(Context c){
        return Settings.Global.getInt(c.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
    }
    static void forget(Context c,Class<?> service){
        state(c,service).edit().clear().commit();
    }
    static void remember(Context c,Class<?> service,WatchWifi wifi){
        state(c,service).edit().clear().putInt("boot",boot(c)).putLong("handle",wifi.handle())
            .putString("address",wifi.address()).putString("gateway",wifi.gateway())
            .putString("router",wifi.router6()).putString("local",wifi.local6()).commit();
    }
    private static boolean allowed(Context c,Class<?> service){
        var saved=state(c,service);
        int current=boot(c);
        if(current<0 || saved.getInt("boot",-1)!=current || !saved.contains("address")
                || !PhoneHost.LOCAL || PhoneHost.paused(c))return false;
        File dir=c.getNoBackupFilesDir();
        if(service==TrustedAssistant.class)return new File(dir,"assistant-trust.json").isFile();
        return new File(dir,"history/health/watch.token").isFile()
            && new File(dir,"history/health/receiver.pem").isFile();
    }
    static boolean restoring(Intent intent){return RESTORE.equals(intent.getAction());}
    static WatchWifi original(Context c,Class<?> service){
        if(!allowed(c,service))return null;
        var saved=state(c,service);
        return new WatchWifi(saved.getLong("handle",-1),saved.getString("address",""),
            saved.getString("gateway",""),saved.getString("router",""),saved.getString("local",""));
    }
    @Override public void onReceive(Context c,Intent intent){
        if(!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction()))return;
        // Catch up any saved overview that predates the final watch batch.
        if(PhoneHost.LOCAL && !PhoneHost.paused(c))HistoryJob.schedule(c,true);
        for(Class<?> service:new Class<?>[]{WatchReceiver.class,TrustedAssistant.class}){
            if(!allowed(c,service)){forget(c,service);continue;}
            try{c.startForegroundService(new Intent(c,service).setAction(RESTORE));}
            catch(IllegalStateException|SecurityException denied){forget(c,service);}
        }
    }
}
