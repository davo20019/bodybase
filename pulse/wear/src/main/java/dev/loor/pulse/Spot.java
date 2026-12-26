package dev.loor.pulse;

/** Only accept a completed, fresh Samsung SpO2 result in the active request. */
final class Spot {
    static boolean valid(Integer status,Integer percent,long time,long from,long now){
        return status!=null && status==2 && percent!=null && percent>0 && percent<=100 &&
            time>=from-1000 && time<=now+1000 && now>=from && now-from<=30000;
    }
    static String failure(int status){
        return switch(status){
            case -4 -> "Movement detected";
            case -5 -> "Weak signal";
            case -6 -> "Timed out";
            default -> "No valid reading";
        };
    }
}
