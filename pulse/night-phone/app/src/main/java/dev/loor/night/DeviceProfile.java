package dev.loor.night;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Discovery and notification contract. Stateful drivers retain their own control paths. */
record DeviceProfile(String id,String name,String kind,UUID service,UUID data,UUID extra,
                     List<String> prefixes,Supplier<DeviceAdapter> decoder){
    DeviceProfile(String id,String name,String kind,String service,String data,String extra,
                  List<String> prefixes,Supplier<DeviceAdapter> decoder){
        this(id,name,kind,UUID.fromString(service),UUID.fromString(data),
            extra==null?null:UUID.fromString(extra),prefixes,decoder);
    }

    static DeviceProfile get(String id){
        for(var d:DeviceRegistry.ALL)if(d.id.equals(id))return d;
        throw new IllegalArgumentException(id);
    }

    boolean isWorkout(){return decoder!=null&&!kind.equals("plx");}

    boolean matchesPrefix(String name){
        for(var prefix:prefixes)if(name.startsWith(prefix))return true;
        return false;
    }

    static DeviceProfile resolve(String kind,Predicate<DeviceProfile> available){
        for(var d:DeviceRegistry.ALL)
            if(d.decoder!=null&&d.kind.equals(kind)&&available.test(d))return d;
        return null;
    }
}
