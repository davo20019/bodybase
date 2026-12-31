package dev.loor.night;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One journal per workout. Only complete, immutable records are eligible for upload. */
final class GymLog {
    static final long LIMIT=12*60*60*1000L;
    // Only these labels can enter the journal. Never persist a Bluetooth name or address.
    private static final Set<String> SOURCES=Set.of("polar_h10","bluetooth","watch","machine","none");
    private final File part;
    final String id;
    private final FileOutputStream stream;
    private long first=-1,last=-1;
    GymLog(File dir,String kind)throws IOException{
        if(!FitnessData.MACHINES.contains(kind))throw new IOException();
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
        id=UUID.randomUUID().toString();
        part=new File(dir,id+".part");
        stream=new FileOutputStream(part);
        stream.write(("{\"kind\":\"portable-workout-v1\",\"id\":\""+id+"\",\"machine\":\""+kind+"\",\"samples\":[\n").getBytes(UTF_8));
    }
    boolean append(long time,FitnessData.Sample sample,String source)throws IOException{
        if(!SOURCES.contains(source)||source.equals("none")!=(sample.pulse==null))
            throw new IOException("Invalid workout pulse source");
        if(first<0)first=time;
        if(time-first>LIMIT||last>=0&&(time-first)/1000<=(last-first)/1000)return false;
        // One synced line keeps the source and its sample together after a crash.
        stream.write((source+"\t"+sample.row(time)+"\n").getBytes(UTF_8));
        stream.getFD().sync();
        last=time;return true;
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
                    String row,previous=null;
                    var changes=new StringJoiner(",","[","]");
                    while((row=in.readLine())!=null){
                        if(!row.endsWith("]"))break; // interrupted final write
                        int tab=row.indexOf('\t');
                        if(tab>=0){
                            String source=row.substring(0,tab);
                            row=row.substring(tab+1);
                            if(!SOURCES.contains(source)||!row.startsWith("[")||row.indexOf(',')<2)
                                throw new IOException("Invalid workout source record");
                            if(!source.equals(previous)){
                                long stamp=Long.parseLong(row.substring(1,row.indexOf(',')));
                                changes.add("["+stamp+",\""+source+"\"]");
                                previous=source;
                            }
                        } // Older unfinished journals contain plain sample arrays.
                        if(any)out.write(',');
                        out.write(row.getBytes(UTF_8));any=true;
                    }
                    out.write(']');
                    if(previous!=null)out.write((",\"heart_rate_sources\":"+changes).getBytes(UTF_8));
                    out.write('}');
                    out.getFD().sync();
                }
            }
            if(any)Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
            Files.delete(part.toPath());
            return any;
        }finally{tmp.delete();}
    }
}
