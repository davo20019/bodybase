package dev.loor.night;

import android.content.Context;
import android.database.sqlite.*;
import java.util.*;
import static dev.loor.night.QnScale.Reading;

/** Review, outbox and the latest acknowledged baseline are separate states.
 * All transitions are local transactions. Only accepted rows can be serialized. */
final class ScaleStore extends SQLiteOpenHelper {
    private static ScaleStore instance;
    static synchronized ScaleStore get(Context c){
        if(instance==null)instance=new ScaleStore(c.getApplicationContext());
        return instance;
    }
    private ScaleStore(Context c){
        super(c,new java.io.File(c.getNoBackupFilesDir(),"weight.db").getAbsolutePath(),null,2);
    }
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE scale(at INTEGER PRIMARY KEY, weight INTEGER NOT NULL,frame TEXT,encoded INTEGER DEFAULT 0,battery INTEGER DEFAULT -1,firmware TEXT,"+
            "status TEXT NOT NULL CHECK(status IN ('review','send','ack')))");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to){
        if(from!=1||to!=2)throw new IllegalStateException();
        db.execSQL("ALTER TABLE scale ADD COLUMN frame TEXT");
        db.execSQL("ALTER TABLE scale ADD COLUMN encoded INTEGER DEFAULT 0");
        db.execSQL("ALTER TABLE scale ADD COLUMN battery INTEGER DEFAULT -1");
        db.execSQL("ALTER TABLE scale ADD COLUMN firmware TEXT");
    }
    private Reading read(android.database.Cursor r){
        return new Reading(r.getLong(0),r.getInt(1),r.getString(2),r.getInt(3)!=0,r.getInt(4),r.getString(5));
    }
    private Reading latest(String clause){
        try(var r=getReadableDatabase().rawQuery("SELECT at,weight,frame,encoded,battery,firmware FROM scale WHERE "+clause+" ORDER BY at DESC LIMIT 1",null)){
            return r.moveToFirst()?read(r):null;
        }
    }
    Reading review(){return latest("status='review'");}
    Reading accepted(){return latest("status!='review'");}
    int pending(){
        try(var r=getReadableDatabase().rawQuery("SELECT count(*) FROM scale WHERE status='send'",null)){
            r.moveToFirst();return r.getInt(0);
        }
    }
    List<Reading> outbox(){
        var all=new ArrayList<Reading>();
        try(var r=getReadableDatabase().rawQuery("SELECT at,weight,frame,encoded,battery,firmware FROM scale WHERE status='send' ORDER BY at",null)){
            while(r.moveToNext())all.add(read(r));
        }
        return all;
    }
    void receive(Reading item){
        var db=getWritableDatabase();db.beginTransaction();
        try{
            var recent=latest("1");
            if(recent==null||recent.weight()!=item.weight()||Math.abs(item.at()-recent.at())>15000){
                var last=accepted();
                boolean ask=QnScale.ask(last==null?0:last.weight(),item.weight());
                db.execSQL("INSERT INTO scale(at,weight,frame,encoded,battery,firmware,status) VALUES(?,?,?,?,?,?,?)",
                    new Object[]{item.at(),item.weight(),item.frame(),item.encoded()?1:0,item.battery(),item.firmware(),ask?"review":"send"});
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    void answer(Reading item,boolean yes){
        getWritableDatabase().execSQL((yes?"UPDATE scale SET status='send'":"DELETE FROM scale")+
            " WHERE status='review' AND at=? AND weight=?",new Object[]{item.at(),item.weight()});
    }
    void acknowledge(Reading item){
        var db=getWritableDatabase();db.beginTransaction();
        try{
            db.execSQL("UPDATE scale SET status='ack' WHERE status='send' AND at=? AND weight=?",
                new Object[]{item.at(),item.weight()});
            db.execSQL("DELETE FROM scale WHERE status='ack' AND at<(SELECT max(at) FROM scale WHERE status='ack')");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
}
