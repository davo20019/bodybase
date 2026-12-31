package dev.loor.night;

import java.io.*;
import java.util.Arrays;

/** One single-channel session. The device clock is relative, independent of phone wall time.
 * Each complete frame is recoverable after interruption. Zero length marks a clean stop. */
final class EcgRecording implements Closeable {
    record Frame(long endNs,int[] microvolts){}
    record Window(String source,int hz,long startedMs,long receivedMs,long samples,int gaps,
                  int[] microvolts,long intervals,boolean finished){}
    private static final int LEGACY=0x45434701, MAGIC=0x45434702, RR=Short.MIN_VALUE, SECONDS=4, MAX_FRAME=4096;
    private final DataOutputStream out;
    private final String source;
    private final int hz;
    private final long started;
    private final int[] trace;
    private int filled,gaps;
    private long samples,lastNs,received,intervals;
    private boolean rrBoundary=true;
    private boolean boundary,failed;

    EcgRecording(File file,String source,int hz,long started)throws IOException{
        if(hz<0||hz>MAX_FRAME)throw new IllegalArgumentException();
        this.source=source;
        this.hz=hz;
        this.started=started;
        trace=new int[hz*SECONDS];
        if(!file.createNewFile())throw new IOException("Session already exists");
        out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file)));
        try{
            out.writeInt(MAGIC);
            out.writeUTF(source);
            out.writeInt(hz);
            out.writeLong(started);
        }catch(IOException e){out.close();throw e;}
    }

    void disconnected(){boundary=rrBoundary=true;}

    // v2 interleaves BLE RR batches and ECG frames in a single deletable file.
    // A negative batch size starts a new RR segment. A zero Hz header means RR only.
    void intervals(int[] ticks,long now)throws IOException{
        if(ticks.length==0)return;
        if(ticks.length>256)throw new IOException("Invalid interval count");
        for(int tick:ticks)if(tick<1||tick>65535)throw new IOException("Invalid interval");
        try{
            out.writeShort(RR);
            out.writeShort(rrBoundary?-ticks.length:ticks.length);
            out.writeLong(now);
            for(int tick:ticks)out.writeShort(tick);
            out.flush();
        }catch(IOException e){failed=true;throw e;}
        intervals+=ticks.length;
        rrBoundary=false;
    }
    void append(Frame frame,long now)throws IOException{
        int[] uv=frame.microvolts();
        int n=uv.length;
        if(hz==0||n==0||n>MAX_FRAME)throw new IOException("Bad frame size");
        long delta=frame.endNs()-lastNs;
        if(samples>0&&!boundary&&delta==0)return; // duplicate notification
        // Allow half a sample of clock jitter. Never join traces across a link or clock reset.
        boolean gap=samples>0&&(boundary||delta<=0||Math.abs(delta*1e-9*hz-n)>0.5);
        try{
            out.writeShort(gap?-n:n);
            out.writeLong(frame.endNs());
            out.writeLong(now);
            for(int value:uv)out.writeInt(value);
            out.flush();
        }catch(IOException e){failed=true;throw e;}
        if(gap){filled=0;gaps++;rrBoundary=true;}
        int take=Math.min(n,trace.length);
        int keep=Math.min(filled,trace.length-take);
        System.arraycopy(trace,filled-keep,trace,0,keep);
        System.arraycopy(uv,n-take,trace,keep,take);
        filled=keep+take;
        samples+=n;
        lastNs=frame.endNs();
        received=now;
        boundary=false;
    }
    Window live(){
        return new Window(source,hz,started,received,samples,gaps,Arrays.copyOf(trace,filled),intervals,false);
    }
    @Override public void close()throws IOException{
        try(out){if(!failed)out.writeShort(0);}
    }

    /** Bounded-memory replay, addressed in recorded seconds. Stop each strip at the next gap. */
    static Window read(File file,int second)throws IOException{
        try(var in=new DataInputStream(new BufferedInputStream(new FileInputStream(file),65536))){
            int version=in.readInt();
            if(version!=MAGIC&&version!=LEGACY)throw new IOException("Unknown recording");
            String source=in.readUTF();
            int hz=in.readInt();
            if(hz<(version==LEGACY?1:0)||hz>MAX_FRAME||second<0)throw new IOException("Invalid recording");
            long started=in.readLong(),samples=0,intervals=0,received=0,target=(long)second*hz;
            int[] trace=new int[hz*SECONDS],block=new int[MAX_FRAME];
            int gaps=0,filled=0;
            boolean done=false,cut=false;
            try{
                while(true){
                    int count=in.readShort();
                    if(count==0){done=true;break;}
                    if(count==RR&&version==MAGIC){
                        int size=Math.abs(in.readShort());
                        if(size==0||size>256)throw new IOException("Invalid RR batch");
                        in.readLong();
                        for(int i=0;i<size;i++)in.readUnsignedShort();
                        intervals+=size;
                        continue;
                    }
                    if(hz==0)throw new IOException("Missing ECG rate");
                    int n=Math.abs(count);
                    if(n>MAX_FRAME)throw new IOException("Invalid frame");
                    in.readLong(); // device endNs
                    long at=in.readLong();
                    for(int i=0;i<n;i++)block[i]=in.readInt();
                    if(count<0){gaps++;if(filled>0)cut=true;}
                    if(!cut&&samples+n>target&&filled<trace.length){
                        if(filled==0)received=at;
                        int from=(int)Math.max(0,target-samples);
                        int take=Math.min(n-from,trace.length-filled);
                        System.arraycopy(block,from,trace,filled,take);
                        filled+=take;
                    }
                    samples+=n;
                }
            }catch(EOFException interrupted){/* Ignore an incomplete final frame. */}
            return new Window(source,hz,started,received,samples,gaps,Arrays.copyOf(trace,filled),intervals,done);
        }
    }
}
