package dev.loor.night;

import com.google.gson.*;
import java.time.*;
import java.util.*;

public final class AirNightChecks {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    static JsonObject packet(int pressure,double flow){
        JsonObject row=new JsonObject();
        row.addProperty("interval_ms",200);
        for(String key:new String[]{"MaskPressure","PatientFlow"}){
            JsonArray samples=new JsonArray();
            for(int i=0;i<5;i++)samples.add(key.equals("MaskPressure")?pressure:flow);
            row.add(key,samples);
        }
        return row;
    }
    public static void main(String[] args){
        ZoneId zone=ZoneId.of("America/New_York");
        for(String day:List.of("2026-03-07","2026-10-31","2026-05-20")){
            ZonedDateTime t=LocalDate.parse(day).atTime(22,0).atZone(zone);
            AirWindow w=new AirWindow(t);
            check(w.eligible(w.start,-1)&&!w.inside(w.start-1)&&!w.inside(w.stop));
            check(new AirWindow(t.plusHours(5)).night==w.night);
            check(w.boundary(w.start,w.night)==w.next);
            check(w.boundary(w.start,-1)==w.stop);
            check(new AirWindow(Instant.ofEpochMilli(w.stop).atZone(zone)).start==w.next);
            check(w.stop==t.plusDays(1).withHour(9).toInstant().toEpochMilli());
        }
        AirGate g=new AirGate();
        ArrayList<JsonObject> saved=new ArrayList<>();
        JsonObject idle=packet(0,0),flat=packet(6,0);
        for(int i=0;i<30;i++)g.accept(idle,saved::add);
        for(int i=0;i<20;i++)g.accept(packet(6,0.15),saved::add);
        check(saved.isEmpty());
        g.accept(idle,saved::add);
        for(int i=0;i<4;i++)g.accept(packet(6,i<2?0.2:-0.2),saved::add);
        check(g.recording()&&saved.size()==4);
        for(int i=0;i<30;i++)g.accept(flat,saved::add);
        check(saved.size()==34);
        for(int i=0;i<6;i++)g.accept(idle,saved::add);
        g.accept(flat,saved::add);
        check(saved.size()==41);
        for(int i=0;i<20;i++)g.accept(idle,saved::add);
        check(!g.recording()&&saved.size()==41);
        for(int i=0;i<8;i++)g.accept(packet(4,i%2==0?0.15:-0.18),saved::add);
        check(g.recording()&&saved.size()==49);
        System.out.println("Night window and airflow tests passed");
    }
}
