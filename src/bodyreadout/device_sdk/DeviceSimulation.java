package dev.loor.night;

import java.nio.BufferUnderflowException;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;

// Offline harness. No Android, network, Bluetooth, recording or account dependencies.
final class DeviceSimulation {
    interface Example {
        byte[] packet(byte[] standard);
        default String expected(String standard){return standard;}
    }

    static String decode(DeviceProfile d,byte[] packet) throws Exception {
        if(d.decoder()!=null){
            var adapter=d.decoder().get();
            byte[] data=DeviceAdapter.decode(adapter,packet);
            if(data==null)return null;
            if(d.kind().equals("plx"))return oxygen(PulseOximeter.measurement(data,false));
            if(d.kind().equals("heart_rate")){
                var bpm=FitnessData.heartRate(data);
                return bpm==null?null:"bpm="+bpm+" rr_ticks="+Arrays.toString(FitnessData.rrTicks(data));
            }
            var s=new FitnessData(d.kind()).feed(data,100);
            if(s==null)return null;
            return d.kind().equals("rower")?"strokes_per_min="+s.rate/2.0:"km_per_hour="+s.speed/100.0;
        }
        switch(d.kind()){
            case "polar_h10": {
                var frame=PolarH10.decode(packet);
                return frame==null?null:"microvolts="+Arrays.toString(frame.microvolts());
            }
            case "qn_scale": {
                int weight=new QnScale(1).finalWeight(packet);
                return weight==0?null:"kg="+weight/100.0;
            }
            case "ua_651": {
                var r=Pressure.decode(packet,ZoneOffset.UTC,1800000000000L).reading();
                return r==null?null:"mmHg="+r.systolic+"/"+r.diastolic;
            }
            case "glucose_meter": {
                var meter=new MeterBatch(-1,ZoneOffset.UTC);
                try{meter.measurement(packet);}catch(BufferUnderflowException e){return null;}
                var entries=meter.finish(new byte[]{6,0,1,1}).entries();
                return entries.isEmpty()?null:"mg_dl="+entries.get(0).value();
            }
            case "o2ring": {
                var ring=new O2Ring(new O2Ring.Link(){
                    public void send(byte[] ignored){}
                    public byte[] receive(){return O2Ring.frame(4,0,1,packet);}
                });
                try{return oxygen(ring.live());}catch(java.io.IOException shortPacket){return null;}
            }
            default: throw new IllegalArgumentException(d.id());
        }
    }

    static String oxygen(PulseOximeter.Reading r){
        return r.oxygen()==0?null:"spo2="+r.oxygen()+" bpm="+r.pulse();
    }

    public static void main(String[] args) throws Exception {
        var d=DeviceProfile.get(args[0]);
        if(d.decoder()!=null){
            var match=DeviceProfile.resolve(d.kind(),p->p.service().equals(d.service())&&p.data().equals(d.data()));
            if(match!=d||DeviceProfile.resolve(d.kind(),p->false)!=null)throw new AssertionError("Discovery failed");
        }
        if(d.id().equals("air11")){
            if(!d.matchesPrefix("aircurve 11")||d.decoder()!=null)throw new AssertionError();
            System.out.println("discovery only");
            return;
        }
        Example example=standard->standard;
        if(Boolean.parseBoolean(args[3])){
            var fixture=Class.forName("dev.loor.night.Example_"+d.id());
            example=(Example)fixture.getDeclaredConstructor().newInstance();
        }
        byte[] raw=example.packet(HexFormat.of().parseHex(args[1]));
        String expected=example.expected(args[2]);
        if(decode(d,new byte[0])!=null||decode(d,new byte[]{0})!=null)
            throw new AssertionError("Accepted missing or truncated packet");
        String value=decode(d,raw);
        if(!expected.equals(value))throw new AssertionError("Expected "+expected+", got "+value);
        System.out.println(value);
    }
}
