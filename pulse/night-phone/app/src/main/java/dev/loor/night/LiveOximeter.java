package dev.loor.night;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** One in-memory window per Bluetooth session. Late callbacks can only reach their old window. */
final class LiveOximeter {
    static final int FRESH_MS=12000, MAX_READINGS=120;
    private static volatile LiveOximeter current=new LiveOximeter();
    private String status="disconnected",contact="unknown";
    private BooleanSupplier linked;
    private long seen=-1,at;
    private PulseOximeter.Reading latest;
    private final ArrayDeque<Point> recent=new ArrayDeque<>();
    private record Point(long elapsed,Reading reading){}
    record Reading(long timestamp_ms,Double spo2_pct,Double pulse_bpm){}
    record Snapshot(String bluetooth_status,boolean connected,String contact,Long timestamp_ms,
                    Long age_ms,boolean fresh,Double spo2_pct,Double pulse_bpm,List<Reading> recent){}

    static LiveOximeter begin(){
        var session=new LiveOximeter();
        session.status="scanning";
        current=session;
        return session;
    }
    static LiveOximeter current(){return current;}

    synchronized void connecting(BooleanSupplier check){
        if(!status.equals("scanning"))return;
        status="connecting";
        linked=check;
    }
    synchronized void connected(){
        if(status.equals("connecting"))status="connected";
    }
    synchronized Reading sample(RingSync.Sample sample,boolean ring,long timestamp,long elapsed){
        if(!status.equals("connected"))return null;
        if(!timely(elapsed))recent.clear();
        seen=elapsed;
        at=timestamp;
        contact=switch(sample.state()){
            case WORN -> "worn";
            case OFF,FINISHED -> "off";
            case UNKNOWN -> "unknown";
        };
        // Standard PLX has no independent ring contact signal.
        latest=ring&&sample.state()!=RingSync.State.WORN?null:sample.reading();
        if(latest==null||(latest.oxygen()<=0&&latest.pulse()<=0)){
            recent.clear();
            return null;
        }
        recent.addLast(new Point(seen,new Reading(at,value(latest.oxygen()),value(latest.pulse()))));
        while(recent.size()>MAX_READINGS||seen-recent.getFirst().elapsed()>120000)recent.removeFirst();
        return ring ? recent.getLast().reading() : null;
    }
    private static Double value(double v){return v>0?v:null;}
    private boolean timely(long now){return seen>=0&&now>=seen&&now-seen<FRESH_MS;}
    synchronized PulseOximeter.Reading display(long now){return timely(now)?latest:null;}
    synchronized void transfer(){
        if(status.equals("connected")){
            clear();
            status="transferring";
        }
    }
    synchronized void disconnect(){
        clear();
        linked=null;
        status="disconnected";
    }
    private void clear(){
        recent.clear();
        latest=null;
        seen=-1;
        contact="unknown";
    }
    synchronized Snapshot snapshot(int limit,long now){
        boolean connected=status.equals("connected")||status.equals("transferring");
        if(connected&&!linked.getAsBoolean()){
            disconnect();
            connected=false;
        }
        boolean timely=timely(now);
        var rows=new ArrayList<Reading>();
        boolean fresh=timely&&!recent.isEmpty();
        if(fresh&&limit>0){
            int skip=recent.size()-limit;
            for(var point:recent)if(skip--<=0&&now-point.elapsed()<=120000)rows.add(point.reading());
        }
        var last=fresh?recent.getLast().reading():null;
        return new Snapshot(status,connected,timely?contact:"unknown",seen<0?null:at,
            seen<0?null:Math.max(0,now-seen),fresh,last==null?null:last.spo2_pct(),
            last==null?null:last.pulse_bpm(),rows);
    }
}
