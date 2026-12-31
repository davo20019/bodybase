package dev.loor.night;

import android.app.job.*;
import android.content.*;
import android.net.*;
import android.security.keystore.*;
import java.io.*;
import java.security.KeyStore;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Pull completed home workouts. Backup is a separate opt-in with an Android Keystore wrapped secret. */
public final class DesktopJob extends JobService {
    private static final int ID=8530;
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    static String keyName(Context c){
        return "bodyreadout-desktop-backup-"+c.getNoBackupFilesDir().getName();
    }
    private final Set<JobParameters> active=ConcurrentHashMap.newKeySet();
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("desktop-link",0);}
    static boolean paired(Context c){return new File(c.getNoBackupFilesDir(),"desktop-link.json").isFile();}
    static boolean wifi(Context c){
        var cm=c.getSystemService(ConnectivityManager.class);
        return HostActivity.wifi(cm,cm.getActiveNetwork())!=null;
    }
    static boolean ready(Context c){
        File[] queued=Push.out(c).listFiles((d,n)->n.endsWith(".json"));
        return !GymService.active&&!Listen.running&&!WatchReceiver.enabled()&&!Push.busy.get()
            &&queued!=null&&queued.length==0&&PressureSync.waiting(c)==0&&Mirror.pending(c).length==0;
    }
    static void schedule(Context c){
        var js=c.getSystemService(JobScheduler.class);
        if(!PhoneHost.LOCAL||!paired(c)){js.cancel(ID);return;}
        if(js.getPendingJob(ID)==null)js.schedule(new JobInfo.Builder(ID,new ComponentName(c,DesktopJob.class))
            .setPersisted(true).setPeriodic(TimeUnit.MINUTES.toMillis(15))
            .setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
            .build());
    }
    static void forgetSecret(Context c)throws Exception{
        if(!prefs(c).edit().remove("secret").commit())throw new IOException();
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if(ks.containsAlias(keyName(c)))ks.deleteEntry(keyName(c));
    }
    static void enable(Context c,String pass)throws Exception{
        if(pass.length()<12)throw new IOException();
        var gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(keyName(c),KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,gen.generateKey());
        byte[] encrypted=cipher.doFinal(pass.getBytes(UTF_8));
        String value=Base64.getEncoder().encodeToString(cipher.getIV())+"."+Base64.getEncoder().encodeToString(encrypted);
        if(!prefs(c).edit().putString("secret",value).commit())throw new IOException();
    }
    private static String password(Context c)throws Exception{
        String[] parts=prefs(c).getString("secret","").split("\\.");
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,ks.getKey(keyName(c),null),new GCMParameterSpec(128,Base64.getDecoder().decode(parts[0])));
        return new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])),UTF_8);
    }
    static String pull(Context c,boolean now)throws Exception{
        if(!paired(c)||!wifi(c))throw new IOException();
        var p=prefs(c);
        long age=System.currentTimeMillis()-p.getLong("backup",0);
        boolean save=p.contains("secret")&&(now||age<0||age>=TimeUnit.DAYS.toMillis(1));
        String result=PhoneHost.call(c,"desktop","sync");
        p.edit().putLong("checked",System.currentTimeMillis()).apply();
        if(save){
            if(!ready(c))throw new IOException();
            result=PhoneHost.call(c,"desktop","backup",password(c));
            p.edit().putLong("backup",System.currentTimeMillis()).apply();
        }
        p.edit().remove("failed").apply();
        return result;
    }
    public boolean onStartJob(JobParameters params){
        active.add(params);
        worker.execute(()->{
            try{
                if(PhoneHost.LOCAL&&active.contains(params)&&paired(this)&&"linked".equals(PhoneHost.call(this,"desktop","status")))
                    pull(this,false);
            }catch(Exception failure){prefs(this).edit().putBoolean("failed",true).apply();}
            finally{if(active.remove(params))jobFinished(params,false);}
        });
        return true;
    }
    public boolean onStopJob(JobParameters params){active.remove(params);return false;}
}
