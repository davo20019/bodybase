package dev.loor.night;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.*;
import java.security.MessageDigest;

final class SoundModel {
    private static final String FILE="yamnet.tflite";
    private static final String SHA="10c95ea3eb9a7bb4cb8bddf6feb02325"+
        "0381008177ac162ce169694d05c317de";
    static InputStream open(Context c)throws IOException{
        try{return c.getAssets().open(FILE);}
        catch(FileNotFoundException e){return c.openFileInput(FILE);}
    }
    static boolean available(Context c){
        try(InputStream in=open(c)){return true;}
        catch(IOException e){return false;}
    }
    static void install(Context c,Uri uri)throws Exception{
        if(!"content".equals(uri.getScheme()))throw new IOException();
        AtomicFile file=new AtomicFile(c.getFileStreamPath(FILE));
        try(InputStream in=c.getContentResolver().openInputStream(uri)){
            FileOutputStream out=file.startWrite();
            try{
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                byte[] buf=new byte[16384];
                int total=0,n;
                while((n=in.read(buf))!=-1){
                    if((total+=n)>8000000)throw new IOException();
                    digest.update(buf,0,n);out.write(buf,0,n);
                }
                String hex=String.format("%064x",new java.math.BigInteger(1,digest.digest()));
                if(!SHA.equals(hex))throw new IOException();
                file.finishWrite(out);
            }catch(Exception e){file.failWrite(out);throw e;}
        }
    }
}
