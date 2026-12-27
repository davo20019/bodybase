package dev.loor.night;

import android.content.Context;

enum SamsungSeries {
    OXYGEN, SKIN;
    boolean enabled(Context c){return false;}
    void choose(Context c){}
    String read(Context c,SyncWindow w,boolean scheduled){throw new UnsupportedOperationException();}
    void status(Context c,String text){}
    static String failure(Throwable error){return "Samsung SDK required";}
}
