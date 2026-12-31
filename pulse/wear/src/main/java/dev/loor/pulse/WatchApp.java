package dev.loor.pulse;

import android.app.Application;
import java.io.File;
import java.util.Set;
import java.util.concurrent.*;

/** Queue recovery ahead of the first new recording, including on a manual launch. */
public final class WatchApp extends Application {
    static final ExecutorService disk=Executors.newSingleThreadExecutor();
    static Future<Set<File>> ready;

    @Override public void onCreate(){
        super.onCreate();
        var dir=getDir("outbox",MODE_PRIVATE);
        ready=disk.submit(()->NightRecovery.prepare(dir));
    }
}
