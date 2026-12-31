package dev.loor.pulse;

import android.app.*;
import android.os.Bundle;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;

/** Exercise Android's actual gzip, JSON and atomic moves in an isolated scratch directory. */
public final class RecoveryChecks extends Instrumentation {
    private static final long EPOCH=1800000000000L;
    private File dir;
    private File part(String id,int n){
        return new File(dir,String.format(Locale.ROOT,"%d_%s_%07d.gz",EPOCH,id,n));
    }
    private File save(String id,int n,boolean end)throws Exception{
        var meta=new JSONObject().put("format",1).put("session",id).put("epoch_ms",EPOCH)
            .put("mode","night").put("sensors",new org.json.JSONArray()).put("part",n).put("final",end);
        File file=part(id,n);
        try(var out=new FileOutputStream(file)){
            PartWriter.write(out,meta.toString(),new StringBuilder("9000000000 -1 0 1 0\n7000000000 -1 0 1 0\n")
                .append(end?"9000000000 -2 0 1\n":""));
        }
        return file;
    }
    private void checkMarker(String id,int n)throws Exception{
        try(var in=new GZIPInputStream(new FileInputStream(part(id,n)))){
            String[] data=new String(in.readAllBytes(),StandardCharsets.UTF_8).split("\n",2);
            var meta=new JSONObject(data[0]);
            if(!meta.getBoolean("final")||!meta.getBoolean("interrupted")||meta.getInt("part")!=n||
                    !id.equals(meta.getString("session"))||meta.getLong("epoch_ms")!=EPOCH||
                    !data[1].equals("9000000000 -2 0 1\n"))throw new AssertionError("Wrong stop");
        }
    }
    private void compactRecovery()throws Exception{
        String id=UUID.randomUUID().toString();
        File file=new File(dir,part(id,0).getName().replace(".gz",".brn"));
        var meta=new JSONObject().put("format",1).put("session",id).put("epoch_ms",EPOCH)
            .put("mode","night").put("sensors",new org.json.JSONArray().put(new JSONObject()))
            .put("part",0).put("final",false);
        StringBuilder rows=new StringBuilder();
        NightBlock block=new NightBlock();
        block.append(rows,9000000000L,0,3,new float[]{Float.MIN_VALUE,-0f});
        block.append(rows,7000000000L,0,3,new float[]{0,1});
        try(var out=new FileOutputStream(file)){block.write(out,meta.toString(),rows);}
        byte[] original=Files.readAllBytes(file.toPath());
        if(WifiLink.drained(dir) || !NightRecovery.prepare(dir).isEmpty())throw new AssertionError("Compact queue");
        checkMarker(id,1);
        if(!Arrays.equals(original,Files.readAllBytes(file.toPath())))throw new AssertionError("Rewrote compact tail");
        NightRecovery.acknowledged(file);
        NightRecovery.acknowledged(part(id,1));
        if(!WifiLink.drained(dir))throw new AssertionError("Compact recovery pending");
    }
    private void checks()throws Exception{
        compactRecovery();
        String sent=UUID.randomUUID().toString(),pending=UUID.randomUUID().toString(),clean=UUID.randomUUID().toString();
        NightRecovery.acknowledged(save(sent,0,false));
        if(!WifiLink.drained(dir))throw new AssertionError("Checkpoint in live upload");
        NightRecovery.acknowledged(save(pending,0,false));
        File tail=save(pending,1,false);
        byte[] original=Files.readAllBytes(tail.toPath());
        NightRecovery.acknowledged(save(clean,0,false));
        File stop=save(clean,1,true);
        File bad=part(UUID.randomUUID().toString(),0);
        Files.write(bad.toPath(),new byte[]{1,2,3});
        if(!NightRecovery.prepare(dir).equals(Set.of(bad))||!bad.exists())throw new AssertionError("Corrupt tail");
        Files.delete(bad.toPath());
        checkMarker(sent,1);
        checkMarker(pending,2);
        if(!Arrays.equals(original,Files.readAllBytes(tail.toPath()))||part(clean,2).exists())
            throw new AssertionError("Rewrote original or closed twice");
        byte[] marker=Files.readAllBytes(part(pending,2).toPath());
        NightRecovery.prepare(dir);
        if(!Arrays.equals(marker,Files.readAllBytes(part(pending,2).toPath())))throw new AssertionError("Lost receipt");
        for(File file:List.of(stop,tail,part(pending,2),part(sent,1)))NightRecovery.acknowledged(file);
        NightRecovery.prepare(dir);
        if(dir.list().length!=0)throw new AssertionError("Stale marker");
    }
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            dir=Files.createTempDirectory(getTargetContext().getCacheDir().toPath(),"recovery").toFile();
            checks();
            result.putString("result","Recovery checks passed");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable error){
            result.putString("error",error.toString());
            finish(Activity.RESULT_CANCELED,result);
        }finally{
            if(dir!=null){
                for(File f:dir.listFiles())f.delete();
                dir.delete();
            }
        }
    }
}
