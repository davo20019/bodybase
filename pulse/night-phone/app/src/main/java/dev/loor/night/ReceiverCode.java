package dev.loor.night;

import java.io.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;

record ReceiverCode(String host,String cert) {
    static ReceiverCode parse(String raw)throws Exception {
        if(raw==null||raw.length()>2500)throw new IOException();
        String[] fields=raw.split("\n",-1);
        if(fields.length!=3||!fields[0].equals("bodybase-pair-v1")||!privateAddress(fields[1]))throw new IOException();
        var input=new ByteArrayInputStream(Base64.getDecoder().decode(fields[2]));
        var cert=(X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(input);
        if(input.available()!=0)throw new IOException();
        cert.checkValidity();
        cert.verify(cert.getPublicKey());
        return new ReceiverCode(fields[1],fields[2]);
    }
    static boolean privateAddress(String value){
        String[] parts=value.split("\\.",-1);
        if(parts.length!=4)return false;
        for(String part:parts)if(!part.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(part)>255)return false;
        int a=Integer.parseInt(parts[0]),b=Integer.parseInt(parts[1]);
        return a==10||a==192&&b==168||a==172&&b>=16&&b<=31;
    }
}
