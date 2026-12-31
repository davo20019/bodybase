package dev.loor.night;

import android.content.Context;
import android.widget.LinearLayout;

// No embedded runtime or listening service in the regular companion.
final class PhoneHost {
    static final boolean LOCAL=false;
    static boolean paused(Context c){return false;}
    static boolean watchReady(){return false;}
    static void openEcg(Context c,String id){}
    static void openWatch(Context c){}
    static boolean openDashboard(Context c,String view){return false;}
    static void initialize(Context c){}
    static boolean redirect(android.app.Activity activity){return false;}
    static void server(NightUi ui,LinearLayout group){}
    static void assistantClients(NightUi ui,LinearLayout group){}
    static Runnable controls(NightUi ui,LinearLayout parent){return null;}
    static String call(Context c,String method,String... args){throw new IllegalStateException();}
}
