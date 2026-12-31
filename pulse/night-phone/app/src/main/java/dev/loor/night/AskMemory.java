package dev.loor.night;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.security.KeyStore;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One completed exchange, outside history exports, desktop sync and Android backup. */
final class AskMemory {
    private static final String ALIAS="bodyreadout.ask.v1";
    private static final int IV_BYTES=12;
    // Preserve save / clear / reopen order across dialogs and activity recreation.
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Context app;
    private final AtomicFile file;

    record Turn(long time,String question,String title,LocalReport.Answer answer,
                String context,JSONArray evidence) {
        byte[] encode()throws Exception{
            return new JSONObject().put("time",time).put("question",question).put("title",title)
                .put("text",answer.text()).put("tip",answer.tip()).put("details",answer.details())
                .put("context",context).put("evidence",evidence).put("local",PhoneHost.LOCAL)
                .toString().getBytes(UTF_8);
        }
        static Turn decode(byte[] data)throws Exception{
            var obj=new JSONObject(new String(data,UTF_8));
            if(obj.getBoolean("local")!=PhoneHost.LOCAL)throw new IOException();
            return new Turn(obj.getLong("time"),obj.getString("question"),obj.getString("title"),
                new LocalReport.Answer(obj.getString("text"),obj.getString("tip"),obj.getString("details")),
                obj.has("context")?obj.getString("context"):null,obj.optJSONArray("evidence"));
        }
    }

    AskMemory(Context context){
        app=context.getApplicationContext();
        file=new AtomicFile(new File(app.getNoBackupFilesDir(),"ask-turn.bin"));
    }
    boolean enabled(){return app.getSharedPreferences("controls",0).getBoolean("rememberAsk",true);}
    void enable(boolean on){
        app.getSharedPreferences("controls",0).edit().putBoolean("rememberAsk",on).apply();
        if(!on)clear();
    }
    private void notice(String message){
        app.getMainExecutor().execute(()->Toast.makeText(app,message,Toast.LENGTH_LONG).show());
    }
    private static KeyStore store()throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }
    private static SecretKey key(boolean create)throws Exception{
        var store=store();
        if(store.containsAlias(ALIAS))return (SecretKey)store.getKey(ALIAS,null);
        if(!create)throw new IOException();
        var generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    private void erase(){
        file.delete();
        try{store().deleteEntry(ALIAS);}
        catch(Exception e){if(file.getBaseFile().exists())notice("Couldn’t clear saved chat. Try again in AI assistants.");}
    }
    void clear(){io.execute(this::erase);}

    void save(Turn turn){
        if(!enabled())return;
        io.execute(()->{
            try{
                Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
                aes.init(Cipher.ENCRYPT_MODE,key(true));
                byte[] iv=aes.getIV(),body=aes.doFinal(turn.encode());
                if(iv.length!=IV_BYTES)throw new IOException();
                var stream=file.startWrite();
                try{
                    stream.write(iv);
                    stream.write(body);
                    file.finishWrite(stream);
                }catch(Exception failure){
                    file.failWrite(stream);
                    throw failure;
                }
            }catch(Exception failure){
                erase();
                notice("Couldn’t save this answer. It’s available until you close the chat.");
            }
        });
    }
    void load(Consumer<Turn> done){
        io.execute(()->{
            Turn turn=null;
            if(enabled()&&file.getBaseFile().exists()){
                try{
                    byte[] box=file.readFully();
                    Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
                    aes.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,box,0,IV_BYTES));
                    turn=Turn.decode(aes.doFinal(box,IV_BYTES,box.length-IV_BYTES));
                }catch(Exception failure){
                    erase();
                    notice("Couldn’t reopen the saved chat. Starting a new chat.");
                }
            }
            Turn result=turn;
            app.getMainExecutor().execute(()->done.accept(result));
        });
    }
}
