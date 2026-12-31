package dev.loor.night;

import java.util.Arrays;
import java.util.Locale;

/** A view of the recorder's existing samples. Owned by the main thread except for the watch snapshot. */
final class WorkoutDisplay {
    static final long FRESH=5000;
    static final int WINDOW=60;
    private final float[] effort=new float[WINDOW];
    private long bucket=-1,started,frame,moved,beat;
    private Integer pulse;
    private FitnessData.Sample latest;
    private String kind,metrics="",summary="";
    private long until;
    private boolean linked,moving,collecting;
    private volatile Snapshot snapshot;
    record Snapshot(String session,String kind,long start,long frame,String phase,String detail){
        String state(long now){
            return phase.equals("Recovery")||now-frame<=FRESH?phase:"Reconnecting";
        }
        String wire(String key,long now){
            if(!key.equals(session))return "";
            String status=state(now);
            return kind+"|"+(now-start)/1000+"|"+status+"|"+(status.equals("Recording")?detail:"");
        }
    }
    String watch(String key,long now){
        var s=snapshot;
        return s==null?"":s.wire(key,now);
    }
    void begin(String type,long now){
        kind=type;started=now;until=0;bucket=-1;beat=0;pulse=null;latest=null;collecting=true;
        Arrays.fill(effort,Float.NaN);
    }
    void sample(FitnessData.Sample s,String key,long now){
        linked=true;frame=now;latest=s;
        moving=s.moving(kind);
        if(moving)moved=now;
        if(s.pulse!=null)pulse(s.pulse,now);
        metrics=s.machineMetrics(kind);
        boolean recovery=!moving&&now-moved>=60000&&pulse!=null&&now-beat<=FRESH;
        snapshot=new Snapshot(key,kind,started,now,moving?"Recording":recovery?"Recovery":"Paused",s.compact(kind));
        long second=(now-started)/1000;
        for(long i=Math.max(bucket+1,second-WINDOW+1);i<=second;i++)effort[(int)(i%WINDOW)]=Float.NaN;
        bucket=second;
        Integer value=switch(kind){case "bike" -> s.power;case "rower" -> s.rate;default -> s.speed;};
        if(value!=null)effort[(int)(second%WINDOW)]=kind.equals("bike")?value:kind.equals("rower")?value/2f:FitnessData.speed(value);
    }
    void pulse(int bpm,long now){pulse=bpm;beat=now;}
    void disconnect(){linked=false;phase("Reconnecting");}
    void recover(){phase("Recovery");}
    private void phase(String phase){
        var s=snapshot;
        if(s!=null)snapshot=new Snapshot(s.session,kind,started,frame,phase,"");
    }
    void end(long now){
        if(!collecting)return;
        summary=clock(moved-started)+" to last movement";
        if(pulse!=null&&now-beat<=FRESH&&beat>moved+10000)summary+="  ·  "+pulse+" bpm in recovery";
        collecting=false;snapshot=null;until=0;
    }
    void saved(long now){until=now+60000;}
    boolean recent(long now){return !collecting&&now<until;}
    boolean live(){return collecting;}
    String name(){return FitnessData.NAMES.get(kind);}
    String status(long now){return collecting?snapshot.state(now):"Saved";}
    String time(long now){return collecting?clock(now-started):summary;}
    String readings(long now){
        if(!collecting)return "";
        String machine=linked&&now-frame<=FRESH&&moving?metrics:"";
        if(pulse==null||now-beat>FRESH)return machine;
        return pulse+" bpm"+(machine.isEmpty()?"":"  ·  "+machine);
    }
    String heart(long now){return collecting&&pulse!=null&&now-beat<=FRESH?pulse.toString():"--";}
    /** The one machine reading worth seeing across the room, with its unit beside it. */
    String output(long now){
        var s=latest;
        boolean fresh=collecting&&linked&&now-frame<=FRESH&&s!=null;
        if(!fresh)return "--";
        return switch(kind){
            case "bike" -> s.power==null?"--":s.power.toString();
            case "rower" -> s.rate==null?"--":Integer.toString(Math.round(s.rate/2f));
            default -> s.speed==null?"--":String.format(Locale.getDefault(),"%.1f",FitnessData.speed(s.speed));
        };
    }
    String outputLabel(){
        return switch(kind){case "bike" -> "Power · W";case "rower" -> "Strokes/min";default -> "Speed · "+FitnessData.speedUnit();};
    }
    /** Cadence, incline and other readings that do not have a tile. */
    String extras(long now){
        var s=latest;
        if(!collecting||!linked||now-frame>FRESH||s==null)return "";
        var values=new java.util.ArrayList<String>();
        if(kind.equals("bike")||kind.equals("rower")){
            if(s.speed!=null)values.add(String.format(Locale.getDefault(),"%.1f %s",FitnessData.speed(s.speed),FitnessData.speedUnit()));
        }
        if(!kind.equals("bike")&&s.power!=null)values.add(s.power+" W");
        if(s.cadence!=null)values.add(Math.round(s.cadence/2f)+" rpm");
        if(!kind.equals("rower")&&s.rate!=null)values.add(Math.round(s.rate/2f)+" steps/min");
        if(s.incline!=null)values.add(String.format(Locale.getDefault(),"%.1f%% grade",s.incline/10.0));
        return String.join("  ·  ",values);
    }
    static String clock(long ms){
        long t=ms/1000;
        return t<3600?String.format(Locale.US,"%d:%02d",t/60,t%60):
            String.format(Locale.US,"%d:%02d:%02d",t/3600,t/60%60,t%60);
    }
    String unit(){return outputLabel();}
    float point(int index,long now){
        long second=(now-started)/1000-WINDOW+1+index;
        return second<0||second>bucket?Float.NaN:effort[(int)(second%WINDOW)];
    }
}
