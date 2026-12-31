package dev.loor.night;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.crypto.generators.SCrypt;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;

/** Platform codecs used by the phone's embedded history readers. */
public final class HostPlatform {
    public static String liveOximeter(int limit){
        var snapshot=LiveOximeter.current().snapshot(limit,android.os.SystemClock.elapsedRealtime());
        return new com.google.gson.GsonBuilder().serializeNulls().create().toJson(snapshot);
    }
    public static String identity() throws Exception {
        var generator=KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var pair=generator.generateKeyPair();
        var name=new X500Name("CN=pulse.local");
        long now=System.currentTimeMillis(),day=86400000L;
        var builder=new JcaX509v3CertificateBuilder(name,new BigInteger(159,new SecureRandom()).setBit(0),
            new Date(now-day),new Date(now+730*day),name,pair.getPublic());
        builder.addExtension(Extension.subjectAlternativeName,false,
            new GeneralNames(new GeneralName(GeneralName.dNSName,"pulse.local")));
        var cert=builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(pair.getPrivate()));
        var text=new StringWriter();
        try(var out=new PemWriter(text)){
            out.writeObject(new PemObject("CERTIFICATE",cert.getEncoded()));
            out.writeObject(new PemObject("PRIVATE KEY",pair.getPrivate().getEncoded()));
        }
        return text.toString();
    }
    public static byte[] derive(byte[] password,byte[] salt){
        return SCrypt.generate(password,salt,32768,8,1,32);
    }
    public static byte[] transform(boolean encrypt,byte[] key,byte[] nonce,byte[] data,byte[] aad) throws Exception {
        if(key.length!=32||nonce.length!=12)throw new IllegalArgumentException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(encrypt?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD(aad);
        return cipher.doFinal(data);
    }
    public static byte[] photo(byte[] data){
        var bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,bounds);
        if(!"image/jpeg".equals(bounds.outMimeType)||Math.min(bounds.outWidth,bounds.outHeight)<32
                ||Math.max(bounds.outWidth,bounds.outHeight)>1600)throw new IllegalArgumentException();
        Bitmap image=BitmapFactory.decodeByteArray(data,0,data.length);
        if(image==null)throw new IllegalArgumentException();
        try{
            var out=new ByteArrayOutputStream();
            if(!image.compress(Bitmap.CompressFormat.JPEG,91,out))throw new IllegalArgumentException();
            return out.toByteArray();
        }finally{image.recycle();}
    }
}
