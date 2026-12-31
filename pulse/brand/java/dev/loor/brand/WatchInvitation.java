package dev.loor.brand;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** The QR stays on the watch. Only an authenticated, encrypted reply travels by intent. */
public final class WatchInvitation {
    private static final String PREFIX="bodyreadout-watch-v1:";
    private static final Base64.Encoder ENCODE=Base64.getUrlEncoder().withoutPadding();
    private static final SecureRandom RANDOM=new SecureRandom();
    public static String create(){
        byte[] key=new byte[32];
        RANDOM.nextBytes(key);
        return PREFIX+ENCODE.encodeToString(key);
    }
    public static boolean accepts(String qr){
        return qr!=null&&qr.startsWith(PREFIX)&&qr.substring(PREFIX.length()).matches("[A-Za-z0-9_-]{43}");
    }
    private static Cipher cipher(String qr,byte[] nonce,int mode)throws Exception{
        if(!accepts(qr)||nonce.length!=12)throw new IllegalArgumentException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode,new SecretKeySpec(Base64.getUrlDecoder().decode(qr.substring(PREFIX.length())),"AES"),
            new GCMParameterSpec(128,nonce));
        c.updateAAD(PREFIX.getBytes(StandardCharsets.US_ASCII));
        return c;
    }
    public static String seal(String qr,String link)throws Exception{
        byte[] nonce=new byte[12];RANDOM.nextBytes(nonce);
        return ENCODE.encodeToString(nonce)+"."+ENCODE.encodeToString(
            cipher(qr,nonce,Cipher.ENCRYPT_MODE).doFinal(link.getBytes(StandardCharsets.US_ASCII)));
    }
    public static String open(String qr,String packet)throws Exception{
        if(packet==null||packet.length()>4000)throw new IllegalArgumentException();
        String[] parts=packet.split("[.]",-1);
        if(parts.length!=2)throw new IllegalArgumentException();
        var decoder=Base64.getUrlDecoder();
        return new String(cipher(qr,decoder.decode(parts[0]),Cipher.DECRYPT_MODE).doFinal(decoder.decode(parts[1])),
            StandardCharsets.US_ASCII);
    }
}
