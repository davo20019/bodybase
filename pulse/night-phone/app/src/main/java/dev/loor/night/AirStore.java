package dev.loor.night;

import android.content.*;
import android.security.keystore.*;
import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Pairing credentials are local to this installation. Only signal blocks enter the outbox. */
final class AirStore {
    private static final String ALIAS="pulse.air11";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("air11",0);}
    private static SecretKey key(boolean create)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);
        Air11.check(create);
        KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
    static void save(Context c,String address,Air11.Pair pair)throws Exception{
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE,key(true));aes.updateAAD(address.getBytes(UTF_8));
        JsonObject payload=new JsonObject();payload.addProperty("id",pair.id);payload.addProperty("key",Air11.hex(pair.key));
        byte[] box=aes.doFinal(payload.toString().getBytes(UTF_8));
        Air11.check(prefs(c).edit().putString("address",address).putString("iv",Air11.hex(aes.getIV()))
            .putString("box",android.util.Base64.encodeToString(box,android.util.Base64.NO_WRAP)).remove("tested").commit());
    }
    static Air11.Pair load(Context c,String address)throws Exception{
        var p=prefs(c);Air11.check(address.equals(p.getString("address","")));
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,Air11.decode(p.getString("iv",""))));
        aes.updateAAD(address.getBytes(UTF_8));
        byte[] raw=aes.doFinal(android.util.Base64.decode(p.getString("box",""),android.util.Base64.NO_WRAP));
        JsonObject item=JsonParser.parseString(new String(raw,UTF_8)).getAsJsonObject();
        return new Air11.Pair(item.get("id").getAsString(),Air11.decode(item.get("key").getAsString()));
    }
    private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"cpap");}
    static File[] pending(Context c){
        File[] files=dir(c).listFiles((d,n)->n.endsWith(".json"));
        return files==null?new File[0]:files;
    }
    static boolean owns(Context c,File f){return dir(c).equals(f.getParentFile());}
    static void ack(Context c,File f)throws IOException{
        Files.delete(f.toPath());
        if(f.getName().startsWith("summary-")){
            if(f.getName().equals(prefs(c).getString("summaryFile","")))
                prefs(c).edit().putString("summaryAck",f.getName()).apply();
        }else prefs(c).edit().putString("ack",f.getName()).apply();
    }
    static void queue(Context c,JsonArray rows,boolean test)throws IOException{

        JsonObject doc=new JsonObject();doc.addProperty("kind","cpap-v1");
        doc.addProperty("at",rows.get(0).getAsJsonObject().get("received_ms").getAsLong());
        doc.addProperty("test",test);doc.add("blocks",rows);
        enqueue(c,doc,false);
    }
    static void summary(Context c,JsonArray days)throws IOException{
        JsonObject doc=new JsonObject();
        doc.addProperty("kind","cpap-summary-v1");doc.addProperty("at",System.currentTimeMillis());
        doc.add("days",days);
        enqueue(c,doc,true);
    }
    private static void enqueue(Context c,JsonObject doc,boolean summary)throws IOException{
        File folder=dir(c);
        if(!folder.isDirectory()&&!folder.mkdirs())throw new IOException();
        String name=(summary?"summary-":"")+UUID.randomUUID()+".json";
        File tmp=File.createTempFile("air-", ".tmp",folder);
        try{
            try(FileOutputStream f=new FileOutputStream(tmp)){
                f.write(doc.toString().getBytes(UTF_8));f.getFD().sync();
            }
            Files.move(tmp.toPath(),new File(folder,name).toPath(),StandardCopyOption.ATOMIC_MOVE);
            prefs(c).edit().putString(summary?"summaryFile":"latest",name).apply();
            PressureSync.retry(c);
        }finally{tmp.delete();}
    }
}
