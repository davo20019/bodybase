package dev.loor.night;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One journal per workout. Only complete, immutable records are eligible for upload. */
final class GymLog {
    static final long LIMIT=12*60*60*1000L;
    private final File part;
    private final FileOutputStream stream;
    private long first=-1,last=-1;
    GymLog(File dir,String kind)throws IOException{
        if(!FitnessData.DATA.containsKey(kind))throw new IOException();
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
        String id=UUID.randomUUID().toString();
        part=new File(dir,id+".part");
        stream=new FileOutputStream(part);
        stream.write(("{\"kind\":\"portable-workout-v1\",\"id\":\""+id+"\",\"machine\":\""+kind+"\",\"samples\":[\n").getBytes(UTF_8));
    }
    void append(long time,FitnessData.Sample sample)throws IOException{
        if(first<0)first=time;
        if(time-first>LIMIT||last>=0&&(time-first)/1000<=(last-first)/1000)return;
        stream.write((sample.row(time)+"\n").getBytes(UTF_8));
        stream.getFD().sync();
        last=time;
    }
    boolean finish()throws IOException{
        stream.close();
        return publish(part);
    }
    static File[] pending(File dir){
        File[] files=dir.listFiles((d,n)->n.endsWith(".json"));
        return files==null?new File[0]:files;
    }
    static void recover(File dir)throws IOException{
        File[] files=dir.listFiles((d,n)->n.endsWith(".part"));
        if(files!=null)for(File part:files)publish(part);
    }
    private static boolean publish(File part)throws IOException{
        File dir=part.getParentFile();
        File target=new File(dir,part.getName().replace(".part",".json"));
        if(target.exists()){Files.delete(part.toPath());return true;}
        File tmp=File.createTempFile("workout",".tmp",dir);
        boolean any=false;
        try{
            try(var in=Files.newBufferedReader(part.toPath(),UTF_8);var out=new FileOutputStream(tmp)){
                String head=in.readLine();
                if(head!=null&&head.endsWith("[")){
                    out.write(head.getBytes(UTF_8));
                    String row;
                    while((row=in.readLine())!=null){
                        if(!row.endsWith("]"))break; // interrupted final write
                        if(any)out.write(',');
                        out.write(row.getBytes(UTF_8));any=true;
                    }
                    out.write("]}".getBytes(UTF_8));
                    out.getFD().sync();
                }
            }
            if(any)Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
            Files.delete(part.toPath());
            return any;
        }finally{tmp.delete();}
    }
}
