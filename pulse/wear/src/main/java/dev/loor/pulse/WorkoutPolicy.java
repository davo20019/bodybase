package dev.loor.pulse;

final class WorkoutPolicy {
    static final long OFFLINE_MS=300_000;
    static boolean ready(int battery,boolean charging,float contact){
        return battery>15 && battery<=100 && !charging && contact==1f;
    }
    static boolean expired(long now,long start,long lastAck){
        return now-Math.max(start,lastAck)>=OFFLINE_MS;
    }
    static long measured(long wall,long elapsed,long sample){
        return sample>=0 && sample<=elapsed && elapsed-sample<5000 ? wall-(elapsed-sample) : 0;
    }
}
