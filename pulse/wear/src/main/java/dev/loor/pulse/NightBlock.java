package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Private night spool. A zero byte plus stream ID in the ASCII rows marks
 * each Android event. Columns are transposed by byte before compression.
 * SDK, state and battery rows stay verbatim, interleaved in callback order. */
final class NightBlock {
    static final String PROTOCOL="bodyreadout-night-v1";
    private static final int MAGIC=0x42524e31, LIMIT=1_000_000;
    private final Map<Integer,Stream> streams=new LinkedHashMap<>();
    private int expanded;

    private static final class Stream {
        byte[] buf=new byte[4096];
        int count;
        final int width;
        long previous;
        Stream(int fields){width=12+4*fields;}
        void word(int v){
            buf[count++]=(byte)(v>>>24);
            buf[count++]=(byte)(v>>>16);
            buf[count++]=(byte)(v>>>8);
            buf[count++]=(byte)v;
        }
        void append(long stamp,int accuracy,float[] values){
            if(count+width>buf.length)buf=Arrays.copyOf(buf,buf.length*2);
            long delta=stamp-previous;
            previous=stamp;
            word((int)(delta>>>32));word((int)delta);word(accuracy);
            for(float v:values)word(Float.floatToRawIntBits(v));
        }
        void columns(DataOutputStream out)throws IOException{
            int n=count/width;
            out.writeByte(width);
            out.writeInt(n);
            byte[] plane=new byte[n];
            for(int k=0;k<width;k++){
                for(int j=0;j<n;j++)plane[j]=buf[k+j*width];
                out.write(plane);
            }
        }
    }

    boolean append(StringBuilder rows,long t,int index,int accuracy,float[] values){
        if(index<0 || index>254 || values.length>60)return false;
        Stream s=streams.get(index);
        if(s==null){s=new Stream(values.length);streams.put(index,s);}
        if(s.width!=12+4*values.length)return false;
        s.append(t,accuracy,values);
        rows.append((char)0).append((char)index);
        // Conservative bound on expanded legacy text, including signed timestamps.
        expanded+=40+18*values.length;
        return true;
    }
    boolean full(int text){return expanded+text>=590000;}
    void write(FileOutputStream file,String header,StringBuilder rows)throws IOException{
        try(GZIPOutputStream gzip=new GZIPOutputStream(file,16384);
            DataOutputStream out=new DataOutputStream(gzip)){
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.writeByte('\n');
            out.writeInt(MAGIC);
            out.writeInt(rows.length());
            out.writeByte(streams.size());
            out.write(rows.toString().getBytes(StandardCharsets.ISO_8859_1));
            for(var entry:streams.entrySet()){
                out.writeByte(entry.getKey());
                entry.getValue().columns(out);
            }
            gzip.finish();
            file.getFD().sync();
        }
    }

    static boolean packed(File file){return file.getName().endsWith(".brn");}
    static boolean queued(File file){
        String name=file.getName();
        return packed(file)||name.endsWith(".gz")||name.endsWith(".spot");
    }
    static byte[] payload(File file,boolean negotiated)throws IOException{
        if(!packed(file)||negotiated)return Files.readAllBytes(file.toPath());
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(GZIPOutputStream out=new GZIPOutputStream(bytes,16384)){
            out.write(expand(file));
        }
        return bytes.toByteArray();
    }

    // For older peers and recovery. Bound every allocation even on a damaged tail.
    private static final class Cursor {
        final byte[] bytes;
        final int width;
        int pos;
        long stamp;
        Cursor(DataInputStream in)throws IOException{
            width=in.readUnsignedByte();
            int n=in.readInt();
            if(width<12 || width%4!=0 || n<1 || n>in.available()/width)
                throw new IOException("Invalid night column");
            bytes=new byte[n*width];
            for(int k=0;k<width;k++)
                for(int j=k;j<bytes.length;j+=width)bytes[j]=in.readByte();
        }
        int word(){
            return (bytes[pos++]<<24)|((bytes[pos++]&255)<<16)|((bytes[pos++]&255)<<8)|(bytes[pos++]&255);
        }
        void row(StringBuilder out,int id)throws IOException{
            if(pos>=bytes.length)throw new IOException("Missing night event");
            int end=pos+width;
            stamp+=((long)word()<<32)|(word()&0xffffffffL);
            out.append(stamp).append(' ').append(id).append(' ').append(word());
            while(pos<end)out.append(' ').append(Float.intBitsToFloat(word()));
            out.append('\n');
        }
    }
    static byte[] expand(File file)throws IOException{
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        try(InputStream in=new GZIPInputStream(new FileInputStream(file),16384)){
            byte[] buf=new byte[16384];
            for(int n;(n=in.read(buf))!=-1;){
                if(body.size()+n>=LIMIT)throw new IOException("Oversized night block");
                body.write(buf,0,n);
            }
        }
        byte[] bytes=body.toByteArray();
        int head=0;
        while(head<bytes.length && bytes[head]!='\n')head++;
        if(head==bytes.length)throw new IOException("Missing night header");
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes,head+1,bytes.length-head-1));
        if(in.readInt()!=MAGIC)throw new IOException("Unknown night block");
        int length=in.readInt(),count=in.readUnsignedByte();
        if(length<0||length>in.available())throw new IOException("Invalid night rows");
        byte[] script=new byte[length];
        in.readFully(script);
        Cursor[] streams=new Cursor[256];
        for(int k=0;k<count;k++){
            int id=in.readUnsignedByte();
            if(streams[id]!=null)throw new IOException("Duplicate night stream");
            streams[id]=new Cursor(in);
        }
        if(in.available()!=0)throw new IOException("Trailing night data");
        StringBuilder out=new StringBuilder(new String(bytes,0,head+1,StandardCharsets.UTF_8));
        for(int i=0;i<length;i++){
            if(script[i]!=0)out.append((char)(script[i]&255));
            else{
                if(++i>=length || streams[script[i]&255]==null)throw new IOException("Invalid night stream");
                streams[script[i]&255].row(out,script[i]&255);
            }
            if(out.length()>=LIMIT)throw new IOException("Oversized night rows");
        }
        for(Cursor c:streams)if(c!=null&&c.pos!=c.bytes.length)throw new IOException("Unused night events");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
}
