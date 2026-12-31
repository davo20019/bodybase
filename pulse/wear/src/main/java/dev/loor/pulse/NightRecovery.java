package dev.loor.pulse;

import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Append-only recovery. A receiver may already have any queued part, even without a receipt. */
final class NightRecovery {
    private static String prefix(File part){
        String name=part.getName();
        return name.substring(0,name.lastIndexOf('_')+1);
    }

    private static int number(File part){
        int start=prefix(part).length();
        return Integer.parseInt(part.getName().substring(start,start+7));
    }

    private static boolean hasNext(File file,int n){
        File next=next(file,n);
        return next.exists() || new File(file.getParentFile(),next.getName().replace(".gz",".brn")).exists();
    }
    private static File next(File part,int number){
        return new File(part.getParentFile(),prefix(part)+String.format(Locale.ROOT,"%07d.gz",number+1));
    }

    // Only inspect the tail. A reboot resets elapsedRealtime, so use the saved session clock.
    private static void marker(File part,File target)throws IOException{
        try(BufferedReader in=new BufferedReader(new InputStreamReader(
                NightBlock.packed(part)?new ByteArrayInputStream(NightBlock.expand(part)):
                new GZIPInputStream(new FileInputStream(part)),StandardCharsets.UTF_8))){
            String header=in.readLine();
            if(header==null)throw new IOException("Missing night header");
            JSONObject meta=new JSONObject(header);
            if(!"night".equals(meta.getString("mode")) || meta.has("benchmark") || meta.getBoolean("final"))return;
            int number=meta.getInt("part");
            String name=String.format(Locale.ROOT,"%013d_%s_%07d.gz",
                meta.getLong("epoch_ms"),meta.getString("session"),number);
            if(!name.equals(part.getName().replace(".brn",".gz")) || number<0 || number>=9999999)throw new IOException("Invalid night part");
            long end=0;
            for(String row;(row=in.readLine())!=null;){
                end=Math.max(end,Long.parseLong(row.substring(0,row.indexOf(' '))));
            }
            meta.put("part",number+1).put("final",true).put("interrupted",true);
            File tmp=new File(target.getPath()+".tmp");
            try{
                try(FileOutputStream out=new FileOutputStream(tmp)){
                    PartWriter.write(out,meta.toString(),new StringBuilder().append(end).append(" -2 0 1\n"));
                }
                Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
            }finally{tmp.delete();}
        }catch(JSONException|IllegalArgumentException|IndexOutOfBoundsException e){throw new IOException("Invalid night tail",e);}
    }

    // Keep just a possible stop marker across the interval between a complete upload
    // and the next local write. It is outside the upload window until a cold start.
    static void acknowledged(File file)throws IOException{
        if(file.getName().matches("[0-9]+_[0-9a-f-]{36}_[0-9]{7}\\.(?:gz|brn)")){
            int n=number(file);
            File checkpoint=new File(file.getParentFile(),prefix(file)+"open");
            if(!hasNext(file,n)){
                Files.deleteIfExists(checkpoint.toPath());
                marker(file,checkpoint);
            }
        }
        Files.delete(file.toPath());
    }

    // Called once before this process writes or uploads anything. Older versions
    // have no checkpoint, but unsent parts still carry the full recording header.
    static Set<File> prepare(File dir)throws IOException{
        File[] files=dir.listFiles();
        if(files==null)throw new IOException("Cannot read outbox");
        Map<String,File> tails=new HashMap<>();
        Set<String> sessions=new HashSet<>();
        Arrays.sort(files);
        for(File file:files){
            String name=file.getName();
            if(!name.matches("[0-9]+_[0-9a-f-]{36}_([0-9]{7}\\.(?:gz|brn)|open)"))continue;
            sessions.add(prefix(file));
            if(NightBlock.queued(file))tails.put(prefix(file),file);
        }
        Set<File> blocked=new HashSet<>();
        for(String key:sessions){
            File tail=tails.get(key), checkpoint=new File(dir,key+"open");
            try{
                if(tail!=null){
                    marker(tail,next(tail,number(tail)));
                    Files.deleteIfExists(checkpoint.toPath());
                }else{
                    try(var in=new BufferedReader(new InputStreamReader(
                            new GZIPInputStream(new FileInputStream(checkpoint)),StandardCharsets.UTF_8))){
                        String header=in.readLine();
                        if(header==null)throw new IOException("Missing checkpoint header");
                        int n=new JSONObject(header).getInt("part");
                        File target=new File(dir,key+String.format(Locale.ROOT,"%07d.gz",n));
                        Files.move(checkpoint.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
                    }
                }
            }catch(IOException|JSONException error){
                // Preserve a damaged tail for inspection without stranding other nights.
                blocked.add(tail==null?checkpoint:tail);
            }
        }
        return blocked;
    }
}
