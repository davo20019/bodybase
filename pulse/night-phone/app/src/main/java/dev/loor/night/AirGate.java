package dev.loor.night;

import com.google.gson.*;
import java.util.*;
import java.util.function.Consumer;

/** Detect the start of supported airflow, not mask contact or breathing events.
 * Only runs during automatic standby. Keep a short candidate in memory.
 * Do not stop on flat flow alone while the machine maintains pressure. */
final class AirGate {
    private final ArrayDeque<JsonObject> pending=new ArrayDeque<>();
    private int duration;
    private boolean recording;
    boolean recording(){return recording;}

    private static boolean above(JsonObject row,String name,double cutoff){
        if(row.has(name))for(JsonElement item:row.getAsJsonArray(name))
            if(!item.isJsonNull()&&item.getAsDouble()>=cutoff)return true;
        return false;
    }
    private static boolean idle(JsonObject row){
        if(!row.has("MaskPressure"))return false;
        boolean valid=false;
        for(JsonElement item:row.getAsJsonArray("MaskPressure")){
            if(item.isJsonNull())continue;
            if(Math.abs(item.getAsDouble())>=0.5)return false;
            valid=true;
        }
        if(row.has("PatientFlow"))for(JsonElement item:row.getAsJsonArray("PatientFlow"))
            if(!item.isJsonNull()&&Math.abs(item.getAsDouble())>=0.03)return false;
        return valid;
    }
    private static int span(JsonObject row){
        for(String name:Air11.SIGNALS)if(row.has(name))
            return row.getAsJsonArray(name).size()*row.get("interval_ms").getAsInt();
        throw new IllegalArgumentException();
    }
    private void clear(){pending.clear();duration=0;}
    void accept(JsonObject row,Consumer<JsonObject> save){
        if(recording){
            if(idle(row)){
                pending.add(row);duration+=span(row);
                if(duration>=15000){clear();recording=false;}
            }else{
                pending.forEach(save);clear();save.accept(row);
            }
            return;
        }
        if(!above(row,"MaskPressure",1.0)){clear();return;}
        pending.add(row);duration+=span(row);
        while(duration>15000)duration-=span(pending.remove());
        if(duration<4000)return;
        boolean in=false,out=false;
        for(JsonObject b:pending)if(b.has("PatientFlow"))
            for(JsonElement v:b.getAsJsonArray("PatientFlow"))if(!v.isJsonNull()){
                in|=v.getAsDouble()>=0.03;
                out|=v.getAsDouble()<=-0.03;
            }
        if(in&&out){
            recording=true;
            pending.forEach(save);
            clear();
        }
    }
}
