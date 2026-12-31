package dev.loor.night;

import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.*;
import java.io.File;

/** Private to this phone. Only boundaries are kept, never guest measurements or identities. */
final class GuestMode extends SQLiteOpenHelper {
    private static GuestMode instance;
    static synchronized GuestMode get(Context context){
        if(instance==null)instance=new GuestMode(context.getApplicationContext());
        return instance;
    }
    GuestMode(Context c){
        super(c,new File(c.getNoBackupFilesDir(),"guest.db").getAbsolutePath(),null,1);
    }
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE sessions(id INTEGER PRIMARY KEY, started INTEGER NOT NULL, ended INTEGER)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to){throw new IllegalStateException();}

    record State(long id,boolean active){}
    private State cached;
    synchronized State state(){
        if(cached==null){
            try(var row=getReadableDatabase().rawQuery("SELECT id,ended FROM sessions ORDER BY id DESC LIMIT 1",null)){
                cached=row.moveToFirst()?new State(row.getLong(0),row.isNull(1)):new State(0,false);
            }
        }
        return cached;
    }

    // Called on explicit start/end only. Do not announce the switch until it is durable.
    synchronized void change(State expected,long now){
        if(!expected.equals(state()))throw new IllegalStateException();
        var db=getWritableDatabase();
        if(expected.active()){
            // A phone clock correction must not invert the saved interval.
            db.execSQL("UPDATE sessions SET ended=max(started,?),started=min(started,?) WHERE id=?",
                new Object[]{now,now,expected.id()});
        }else{
            db.execSQL("INSERT INTO sessions(started) VALUES(?)",new Object[]{now});
        }
        cached=null;
    }

    private boolean overlaps(long first,long last){
        return DatabaseUtils.longForQuery(getReadableDatabase(),
            "SELECT EXISTS(SELECT 1 FROM sessions WHERE started<=? AND (ended IS NULL OR ended>=?))",
            new String[]{Long.toString(last),Long.toString(first)})!=0;
    }

    // The cuff sends whole local seconds, decoded using the cuff's last synchronized zone.
    // Never prune by receipt date. Several guest sessions may precede the next connection.
    synchronized boolean skipCuff(Pressure.Result result){
        State s=state();
        if(s.active())return true;
        if(s.id()==0||result.reading()==null)return false;
        long at=result.reading().at;
        return overlaps(at,at+999);
    }

    // The scale has no measurement timestamp. Reject a link that touched a guest session,
    // even if the final Bluetooth callback runs after End. A fresh link can still replay a
    // weight, so require owner confirmation before it can leave the review inbox.
    enum Weight { SKIP, REVIEW, NORMAL }
    synchronized Weight weight(State connected,long received){
        State s=state();
        if(s.active()||!s.equals(connected))return Weight.SKIP;
        if(s.id()==0)return Weight.NORMAL;
        return overlaps(received,received)?Weight.SKIP:Weight.REVIEW;
    }
}
