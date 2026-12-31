package dev.loor.pulse;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

final class NightCommand {
    static String[] verify(String uri,String token,long now,long previous) {
        return signed(uri,token,now,previous,"night-v1/(start|stop|check|wake)");
    }
    static String[] verifyInvestigation(String uri,String token,long now,long previous){
        return signed(uri,token,now,previous,"investigate-v1/(prepare|finish|cancel)");
    }
    static String[] verifyCuff(String uri,String token,long now,long previous){
        return signed(uri,token,now,previous,"cuff-v1/(ecg|test)");
    }
    static String[] verifyWorkout(String uri,String token,long now,long previous) {
        return signed(uri,token,now,previous,"workout-v1/(start|stop)");
    }
    private static String[] signed(String uri,String token,long now,long previous,String path){
        if(token==null || !token.matches("[a-f0-9]{64}") || uri==null ||
            !uri.matches("workoutpulse://"+path+"/[a-f0-9]{32}/[0-9]{13}/[a-f0-9]{64}"))return null;
        String[] items=uri.substring("workoutpulse://".length()).split("/");
        long issued=Long.parseLong(items[3]);
        if(issued<=previous || Math.abs(now-issued)>45000)return null;
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
            byte[] actual=mac.doFinal(String.join("/",items[0],items[1],items[2],items[3]).getBytes(StandardCharsets.US_ASCII));
            byte[] supplied=new byte[32];
            for(int i=0;i<32;i++)supplied[i]=(byte)Integer.parseInt(items[4].substring(i*2,i*2+2),16);
            return MessageDigest.isEqual(actual,supplied)?items:null;
        }catch(Exception ex){return null;}
    }
}
