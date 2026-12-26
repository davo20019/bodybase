package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/** Night only. One worker owns this snapshot. The directory remains authoritative. */
final class UploadWindow {
    private final Deque<File> ready=new ArrayDeque<>();
    private final Deque<File> sent=new ArrayDeque<>();

    boolean load(File spool){
        if(!empty())return true;
        File[] parts=spool.listFiles((dir,name)->name.endsWith(".gz")||name.endsWith(".spot"));
        if(parts==null)return false;
        Arrays.sort(parts);
        for(File part:parts)ready.addLast(part);
        return true;
    }
    File next(){
        if(sent.size()>=6 || ready.isEmpty())return null;
        File file=ready.removeFirst();
        sent.addLast(file);
        return file;
    }
    static byte[] header(File file,int length){
        return ((file.getName().endsWith(".spot")?"O ":"B ")+length+"\n").getBytes(StandardCharsets.US_ASCII);
    }
    // Combine small headers and bodies into TLS writes. Each file still gets its own receipt.
    void sendReady(OutputStream socket,BooleanSupplier stopped)throws IOException{
        if(!more() || sent.size()>=6)return;
        BufferedOutputStream out=new BufferedOutputStream(socket,65536);
        File file;
        while(!stopped.getAsBoolean() && (file=next())!=null){
            int size=Math.toIntExact(file.length());
            out.write(header(file,size));
            if(Files.copy(file.toPath(),out)!=size)throw new IOException("Part length changed");
        }
        if(!stopped.getAsBoolean())out.flush();
    }
    File acknowledge(){return sent.pollFirst();}
    boolean empty(){return ready.isEmpty() && sent.isEmpty();}
    boolean more(){return !ready.isEmpty();}
    void reset(){ready.clear();sent.clear();}
}
