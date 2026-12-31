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
        super(c,new java.io.File(c.getNoBackupFilesDir(),"weight.db").getAbsolutePath(),null,3);
    }
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE scale(at INTEGER PRIMARY KEY, weight INTEGER NOT NULL,frame TEXT,encoded INTEGER DEFAULT 0,battery INTEGER DEFAULT -1,firmware TEXT,"+
            "status TEXT NOT NULL CHECK(status IN ('review','send','ack')),quiet INTEGER NOT NULL DEFAULT 0)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to){
        if(from<1||from>2||to!=3)throw new IllegalStateException();
        if(from==1){
            db.execSQL("ALTER TABLE scale ADD COLUMN frame TEXT");
            db.execSQL("ALTER TABLE scale ADD COLUMN encoded INTEGER DEFAULT 0");
            db.execSQL("ALTER TABLE scale ADD COLUMN battery INTEGER DEFAULT -1");
            db.execSQL("ALTER TABLE scale ADD COLUMN firmware TEXT");
        }
        db.execSQL("ALTER TABLE scale ADD COLUMN quiet INTEGER NOT NULL DEFAULT 0");
        quietOutliers(db);
    }
    // Keep unconfirmed rows private. Without a baseline the subquery returns NULL.
    private static void quietOutliers(SQLiteDatabase db){
        db.execSQL("UPDATE scale SET quiet=1 WHERE status='review' AND quiet=0 AND "+
            "abs(weight-(SELECT weight FROM scale WHERE status!='review' ORDER BY at DESC LIMIT 1))>?",
            new Object[]{QnScale.QUIET_LIMIT});
    }
    private Reading read(android.database.Cursor r){
        return new Reading(r.getLong(0),r.getInt(1),r.getString(2),r.getInt(3)!=0,r.getInt(4),r.getString(5));
    }
    private Reading latest(String clause){
        try(var r=getReadableDatabase().rawQuery("SELECT at,weight,frame,encoded,battery,firmware FROM scale WHERE "+clause+" ORDER BY at DESC LIMIT 1",null)){
            return r.moveToFirst()?read(r):null;
        }
    }
    Reading review(){return latest("status='review' AND quiet=0");}
    boolean hasOutliers(){return latest("status='review' AND quiet=1")!=null;}
    Reading accepted(){return latest("status!='review'");}
    int pending(){
        try(var r=getReadableDatabase().rawQuery("SELECT count(*) FROM scale WHERE status='send'",null)){
            r.moveToFirst();return r.getInt(0);
        }
    }
    List<Reading> outbox(){return entries("status='send' ORDER BY at");}
    List<Reading> outliers(){return entries("status='review' AND quiet=1 ORDER BY at DESC");}
    private List<Reading> entries(String clause){
        var all=new ArrayList<Reading>();
        try(var r=getReadableDatabase().rawQuery("SELECT at,weight,frame,encoded,battery,firmware FROM scale WHERE "+clause,null)){
            while(r.moveToNext())all.add(read(r));
        }
        return all;
    }
    void receive(Reading item,GuestMode.Weight decision){
        if(decision==GuestMode.Weight.SKIP)return;
        var db=getWritableDatabase();db.beginTransaction();
        try{
            var recent=latest("1");
            if(recent==null||recent.weight()!=item.weight()||Math.abs(item.at()-recent.at())>15000){
                var last=accepted();
                var action=QnScale.action(last==null?0:last.weight(),item.weight(),decision==GuestMode.Weight.REVIEW);
                db.execSQL("INSERT INTO scale(at,weight,frame,encoded,battery,firmware,status,quiet) VALUES(?,?,?,?,?,?,?,?)",
                    new Object[]{item.at(),item.weight(),item.frame(),item.encoded()?1:0,item.battery(),item.firmware(),
                        action==QnScale.Action.ACCEPT?"send":"review",action==QnScale.Action.QUIET?1:0});
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    void answer(Reading item,boolean yes){
        var db=getWritableDatabase();db.beginTransaction();
        try{
            db.execSQL((yes?"UPDATE scale SET status='send',quiet=0":"DELETE FROM scale")+
                " WHERE status='review' AND at=? AND weight=?",new Object[]{item.at(),item.weight()});
            if(yes)quietOutliers(db);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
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
