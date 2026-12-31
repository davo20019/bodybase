package dev.loor.brand;

import android.content.Context;
import android.database.sqlite.*;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import dev.loor.brand.PulseWindow.Point;

/** Rolling device-local cache. Writes are idempotent, including full resends after Wi-Fi loss. */
public final class PulseStore extends SQLiteOpenHelper {
    private static PulseStore instance;
    public static synchronized PulseStore get(Context context){
        if(instance==null)instance=new PulseStore(context.getApplicationContext());
        return instance;
    }
    private PulseStore(Context c){
        super(c,new File(c.getNoBackupFilesDir(),"day-pulse.db").getAbsolutePath(),null,1);
    }
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE pulse(minute INTEGER PRIMARY KEY,at INTEGER NOT NULL,bpm INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int before,int after){throw new IllegalStateException();}
    private void prune(SQLiteDatabase db,long now){
        db.delete("pulse","minute < ? OR minute > ?",new String[]{
            Long.toString(PulseWindow.start(now)/60000),Long.toString(now/60000+1)});
    }
    public synchronized void save(List<Point> points,long now){
        var db=getWritableDatabase();
        db.beginTransaction();
        try(var insert=db.compileStatement("INSERT OR IGNORE INTO pulse VALUES (?,?,?)")){
            prune(db,now);
            for(var p:points){
                insert.bindLong(1,p.at()/60000);insert.bindLong(2,p.at());insert.bindLong(3,p.bpm());
                insert.executeInsert();
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public synchronized List<Point> read(long now){
        var db=getWritableDatabase();
        prune(db,now);
        var result=new ArrayList<Point>();
        try(var rows=db.rawQuery("SELECT at,bpm FROM pulse WHERE at<=? ORDER BY minute",new String[]{Long.toString(now)})){
            while(rows.moveToNext())result.add(new Point(rows.getLong(0),rows.getInt(1)));
        }
        return result;
    }
}
