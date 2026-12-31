package dev.loor.night;

import android.app.*;
import android.os.*;
import java.nio.*;
import java.time.*;
import java.util.concurrent.*;
import static dev.loor.night.GuestMode.Weight.*;

/** Use a fresh -PpublicBuild -PguestChecks debug install on a disposable emulator. */
public final class GuestChecks extends Instrumentation {
    private static final long T=LocalDateTime.of(2025,6,2,12,0).toInstant(ZoneOffset.UTC).toEpochMilli();
    private static Pressure.Result cuff(int seconds){
        var stamp=LocalDateTime.ofInstant(Instant.ofEpochMilli(T+seconds*1000L),ZoneOffset.UTC);
        var b=ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte)2).putShort((short)119).putShort((short)78).putShort((short)0).put(Pressure.clock(stamp));
        var r=Pressure.decode(b.array(),ZoneOffset.UTC,T+86400000);
        check(r.reading()!=null);
        return r;
    }
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private static void migration(ScaleStore store,int version){
        try(var db=android.database.sqlite.SQLiteDatabase.create(null)){
            db.execSQL("CREATE TABLE scale(at INTEGER PRIMARY KEY,weight INTEGER NOT NULL,status TEXT NOT NULL"+
                (version==2?",frame TEXT,encoded INTEGER DEFAULT 0,battery INTEGER DEFAULT -1,firmware TEXT":"")+")");
            db.execSQL("INSERT INTO scale(at,weight,status) VALUES (1,6100,'ack'),(2,3000,'review'),(3,8200,'review'),(4,7200,'send')");
            store.onUpgrade(db,version,3);
            try(var cursor=db.rawQuery("SELECT quiet,status FROM scale ORDER BY at",null)){
                check(cursor.moveToNext()&&cursor.getInt(0)==0&&"ack".equals(cursor.getString(1)));
                check(cursor.moveToNext()&&cursor.getInt(0)==1&&"review".equals(cursor.getString(1)));
                check(cursor.moveToNext()&&cursor.getInt(0)==0&&"review".equals(cursor.getString(1)));
                check(cursor.moveToNext()&&cursor.getInt(0)==0&&"send".equals(cursor.getString(1)));
            }
        }
    }
    private static void flush()throws Exception{
        var field=PressureSync.class.getDeclaredField("writer");
        field.setAccessible(true);
        ((ExecutorService)field.get(null)).submit(()->{}).get(5,TimeUnit.SECONDS);
    }
    private boolean nano;
    @Override public void onCreate(Bundle args){super.onCreate(args);nano=args!=null&&"true".equals(args.getString("nano"));start();}
    @Override public void onStart(){
        Bundle out=new Bundle();
        String step="isolated install";
        try{
            var c=getTargetContext();
            check(c.getPackageName().equals("dev.loor.night.guestcheck")&&!PhoneHost.LOCAL);
            if(Build.VERSION.SDK_INT>=34){
                step="heart rate storage and expiry";
                DayPulseAndroidChecks.run(c);
            }
            if(nano){
                step="built-in AI";
                new NanoChecks(this).run();
                out.putString("result","Built-in AI and manual reports passed");
                finish(Activity.RESULT_OK,out);
                return;
            }
            var mode=GuestMode.get(c);
            var db=ScaleStore.get(c);
            step="upgrade pending scale readings";
            migration(db,1);migration(db,2);
            step="first reading and silent outliers";
            var before=mode.state();
            check(before.id()==0&&!before.active()&&mode.weight(before,T-1)==NORMAL);
            var own=new QnScale.Reading(T-60000,7200);
            db.receive(own,NORMAL);
            check(own.equals(db.review())&&db.accepted()==null);
            db.answer(own,true);
            var far=new QnScale.Reading(T-50000,6199);
            db.receive(far,NORMAL);
            db.receive(new QnScale.Reading(T-49000,6199),NORMAL);
            check(db.review()==null&&db.hasOutliers()&&db.outliers().size()==1);
            check(db.outbox().size()==1&&db.accepted().equals(own));
            var edge=new QnScale.Reading(T-40000,8200);
            db.receive(edge,NORMAL);
            check(edge.equals(db.review())&&db.outliers().get(0).equals(far));
            db.answer(edge,false);db.answer(far,false);
            check(!db.hasOutliers()&&db.review()==null&&db.accepted().equals(own));
            PressureSync.receive(c,cuff(-20));
            flush();
            check(db.pending()==1&&PressureSync.count(c)==1);

            step="active session and reopen";
            mode.change(before,T+500);
            var during=mode.state();
            try(var reopened=new GuestMode(c)){check(reopened.state().active());}
            check(mode.weight(before,T+2000)==SKIP&&mode.weight(during,T+2000)==SKIP);
            db.receive(new QnScale.Reading(T+2000,7201),mode.weight(during,T+2000));
            PressureSync.receive(c,cuff(3));
            PressureSync.receive(c,Pressure.decode(null,ZoneOffset.UTC,T));
            flush();
            check(!PressureSync.prefs(c).contains("skipReason"));
            check(db.review()==null&&db.pending()==1&&PressureSync.count(c)==1);

            step="multiple intervals and delayed Bluetooth";
            mode.change(during,T+10500);
            mode.change(mode.state(),T+30000);
            mode.change(mode.state(),T+40000);
            var after=mode.state();
            try(var reopened=new GuestMode(c)){
                check(!reopened.state().active());
                for(int second:new int[]{0,3,10,30,35,40}){
                    check(reopened.skipCuff(cuff(second)));
                    PressureSync.receive(c,cuff(second));
                }
                for(int second:new int[]{-1,11,29,41})check(!reopened.skipCuff(cuff(second)));
                check(reopened.weight(before,T+60000)==SKIP&&reopened.weight(during,T+60000)==SKIP);
                check(reopened.weight(after,T+30000)==SKIP&&reopened.weight(after,T+60000)==REVIEW);
            }
            flush();
            check(PressureSync.count(c)==1&&Latest.get(c,"pressure").at()==T-20000);
            PressureSync.receive(c,cuff(41));flush();
            check(PressureSync.count(c)==2&&Latest.get(c,"pressure").at()==T+41000);

            step="same-weight replay stays out of history";
            var replay=new QnScale.Reading(T+60000,7200);
            db.receive(replay,mode.weight(after,replay.at()));
            check(db.review()!=null&&db.pending()==1&&db.accepted().at()==own.at());
            db.answer(replay,false);
            check(db.review()==null&&db.pending()==1);
            var next=new QnScale.Reading(T+90000,7202);
            db.receive(next,mode.weight(after,next.at()));
            db.answer(next,true);
            check(db.pending()==2&&db.accepted().at()==next.at());
            step="recover a quiet reading after sharing";
            var saved=new QnScale.Reading(T+120000,8500);
            db.receive(saved,mode.weight(after,saved.at()));
            check(db.review()==null&&db.hasOutliers()&&db.pending()==2);
            db.answer(saved,true);
            check(db.pending()==3&&db.accepted().equals(saved)&&!db.hasOutliers());
            var close=new QnScale.Reading(T+150000,8501);
            db.receive(close,mode.weight(after,close.at()));
            check(close.equals(db.review())&&db.pending()==3);
            db.answer(close,false);
            out.putString("result","Guest sessions, cuff, scale migration, replay, quarantine and recovery passed");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable e){
            out.putString("result",step+" "+e.getClass().getSimpleName());
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}
