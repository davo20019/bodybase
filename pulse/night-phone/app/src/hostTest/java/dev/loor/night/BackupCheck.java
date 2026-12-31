package dev.loor.night;

import android.content.*;
import java.io.*;
import java.util.UUID;

/** Run the background backup path against the generated emulator profile only. */
public final class BackupCheck {
    public static void run(Context app,File profile,String pass)throws Exception{
        if(!app.getPackageName().equals("dev.loor.night.preview")||
                !profile.getParentFile().equals(app.getCacheDir()))throw new IllegalStateException();
        String name=UUID.randomUUID().toString();
        Context context=new ContextWrapper(app){
            public Context getApplicationContext(){return this;}
            public File getNoBackupFilesDir(){return profile;}
            public File getDir(String dir,int mode){
                File local=new File(profile,dir);local.mkdirs();return local;
            }
            public SharedPreferences getSharedPreferences(String key,int mode){
                return app.getSharedPreferences(name,mode);
            }
        };
        try{
            DesktopJob.enable(context,pass);
            var prefs=DesktopJob.prefs(context);
            if(prefs.getString("secret","").contains(pass))throw new AssertionError();
            DesktopJob.pull(context,false);
            long stamp=prefs.getLong("backup",0);
            if(stamp==0)throw new AssertionError();
            DesktopJob.pull(context,false);
            if(prefs.getLong("backup",0)!=stamp)throw new AssertionError();
        }finally{
            DesktopJob.forgetSecret(context);
            app.deleteSharedPreferences(name);
        }
    }
}
