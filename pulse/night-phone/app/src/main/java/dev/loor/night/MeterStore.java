package dev.loor.night;

import android.content.*;
import android.database.sqlite.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Private, backup-excluded inbox. Keep unmarked rows for later answers even after upload. */
final class MeterStore extends SQLiteOpenHelper {
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static MeterStore instance;
    static synchronized MeterStore get(Context c){
        if(instance==null)instance=new MeterStore(c.getApplicationContext());
        return instance;
    }
    private final Context app;
    private MeterStore(Context c){
        super(c,new java.io.File(c.getNoBackupFilesDir(),"guide.db").getAbsolutePath(),null,1);
        app=c;
    }
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE devices(address TEXT PRIMARY KEY,seq INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE inbox(id INTEGER PRIMARY KEY AUTOINCREMENT,at INTEGER NOT NULL,"+
                "mg INTEGER NOT NULL,meal TEXT,dirty INTEGER NOT NULL DEFAULT 1)");
        db.execSQL("CREATE INDEX pending ON inbox(dirty)");
        db.execSQL("CREATE TABLE receipt(singleton INTEGER PRIMARY KEY,received INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to){throw new IllegalStateException();}
    private int number(String sql,String... args){
        try(var c=getReadableDatabase().rawQuery(sql,args)){return c.moveToFirst()?c.getInt(0):-1;}
    }
    int last(String address){return number("SELECT seq FROM devices WHERE address=?",address);}
    int pending(){return number("SELECT count(*) FROM inbox WHERE dirty=1");}
    boolean delivered(){return number("SELECT received FROM receipt WHERE singleton=1")==1;}
    int missing(){return number("SELECT count(*) FROM inbox WHERE meal IS NULL");}

    void save(String address,MeterBatch.Result completed){
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try{
            int prior=last(address);
            for(var e:completed.entries()){
                if(e.sequence()<=prior)continue;
                // Re-pairing under another address may replay an outstanding prompt.
                db.execSQL("INSERT INTO inbox(at,mg,meal) SELECT ?,?,? WHERE NOT EXISTS "+
                    "(SELECT 1 FROM inbox WHERE at=? AND mg=?)",
                    new Object[]{e.at(),e.value(),e.timing().wire,e.at(),e.value()});
            }
            if(completed.last()>prior)db.execSQL("INSERT OR REPLACE INTO devices VALUES(?,?)",
                    new Object[]{address,completed.last()});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        for(var e:completed.entries())Latest.note(app,"glucose",e.at(),Integer.toString(e.value()));
    }

    private static final String UNSURE="unsure";
    record Item(long id,long at,int value,String mark) {
        byte[] payload(){
            // "Not sure" ends the question. The reading keeps no timing, as before it was asked.
            String when=mark==null||mark.equals(UNSURE)?"null":"\""+mark+"\"";
            return ("{\"kind\":\"glucose-v1\",\"at\":"+at+",\"mg_dl\":"+value+
                ",\"when\":"+when+",\"source\":\"Accu-Chek Guide\"}").getBytes(StandardCharsets.UTF_8);
        }
    }
    List<Item> rows(boolean unlabeled,int limit){
        String filter=unlabeled?"meal IS NULL ORDER BY at DESC,id DESC":"dirty=1 ORDER BY id";
        List<Item> out=new ArrayList<>();
        try(var c=getReadableDatabase().rawQuery("SELECT id,at,mg,meal FROM inbox WHERE "+filter+" LIMIT "+limit,null)){
            while(c.moveToNext())out.add(new Item(c.getLong(0),c.getLong(1),c.getInt(2),c.getString(3)));
        }
        return out;
    }
    boolean answer(long id,Glucose.Timing timing){
        SQLiteDatabase db=getWritableDatabase();
        // Already delivered without timing: nothing left to send, so only the question goes away.
        if(timing==Glucose.Timing.UNSURE&&db.delete("inbox","id=? AND meal IS NULL AND dirty=0",new String[]{""+id})==1)
            return false;
        ContentValues patch=new ContentValues();
        patch.put("meal",timing==Glucose.Timing.UNSURE?UNSURE:timing.wire);patch.put("dirty",1);
        return db.update("inbox",patch,"id=? AND meal IS NULL",new String[]{""+id})==1;
    }
    void acknowledge(Item sent){
        // The user can choose a meal while the initial null upload is in flight.
        // Only the exact revision that earned this ACK can leave the outbox.
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try{
            if(sent.mark==null)db.execSQL("UPDATE inbox SET dirty=0 WHERE id=? AND meal IS NULL",new Object[]{sent.id});
            else db.delete("inbox","id=? AND meal=?",new String[]{""+sent.id,sent.mark});
            db.execSQL("INSERT OR REPLACE INTO receipt VALUES(1,1)");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
}
