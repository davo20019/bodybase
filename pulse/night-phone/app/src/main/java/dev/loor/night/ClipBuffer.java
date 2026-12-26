package dev.loor.night;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;

/** A single microphone clock feeds both the classifier and 16 kHz mono PCM. */
final class ClipBuffer {
    interface Sink { void send(long start,byte[] pcm); }
    static final int MS=975, N=15600, PAD=5, MAX=15;
    private final boolean entire;
    private final Sink sink;
    private final ArrayDeque<short[]> before=new ArrayDeque<>();
    private final ByteArrayOutputStream block=new ByteArrayOutputStream(MAX*N*2);
    private final byte[] raw=new byte[N*2];
    private long start,last=-1;
    private int tail;
    ClipBuffer(boolean entire,Sink sink){this.entire=entire;this.sink=sink;}
    void accept(long at,short[] pcm,boolean match){
        if(pcm==null || last!=-1 && at!=last+MS) finish();
        if(pcm==null)return;
        if(pcm.length!=N)throw new IllegalArgumentException();
        last=at;
        if(entire||match||tail>0){
            while(!before.isEmpty())append(at-before.size()*MS,before.remove());
            append(at,pcm);
            if(!entire){
                if(match)tail=PAD;
                else if(--tail==0)flush();
            }
        }else{
            if(before.size()==PAD)before.remove();
            before.add(pcm.clone());
        }
    }
    private void append(long t,short[] pcm){
        if(block.size()==0)start=t;
        for(int i=0;i<N;i++){raw[2*i]=(byte)pcm[i];raw[2*i+1]=(byte)(pcm[i]>>8);}
        block.write(raw,0,raw.length);
        if(block.size()>=MAX*N*2)flush();
    }
    private void flush(){
        if(block.size()>0){sink.send(start,block.toByteArray());block.reset();}
    }
    void finish(){flush();tail=0;last=-1;before.clear();}
}
