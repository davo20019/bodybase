package dev.loor.night;

import android.annotation.SuppressLint;
import android.media.*;
import java.util.Arrays;
import org.json.JSONArray;

/** Explicit opt-in only. No audio recording file or replay buffer. */
final class BreathMic {
    private AudioRecord input;
    private Thread worker;
    private volatile boolean running,failed;
    boolean failed(){return failed;}
    private final JSONArray levels=new JSONArray();
    @SuppressLint("MissingPermission") // permission verified by BreathActivity before dispatch
    void start(long origin){
        int mono=AudioFormat.CHANNEL_IN_MONO,pcm=AudioFormat.ENCODING_PCM_16BIT;
        int min=AudioRecord.getMinBufferSize(16000,mono,pcm);
        if(min<0)throw new IllegalStateException();
        input=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,mono,pcm,Math.max(min,16000));
        input.startRecording();
        if(input.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IllegalStateException();
        running=true;
        worker=new Thread(()->read(origin),"Check energy");
        worker.start();
    }
    private void read(long origin){
        short[] pcm=new short[1600];
        long prev=-60;
        try{
            while(running){
                int n=input.read(pcm,0,pcm.length,AudioRecord.READ_BLOCKING);
                if(!running)break;
                if(n<=0){failed=true;break;}
                long t=android.os.SystemClock.elapsedRealtime()-origin-50;
                Integer energy=n==pcm.length?BreathEnergy.level(pcm):null;
                Arrays.fill(pcm,(short)0);
                if(energy!=null&&t>=prev+60&&t<143000){
                    levels.put(new JSONArray().put(t).put(energy.intValue()));prev=t;
                }
            }
        }finally{Arrays.fill(pcm,(short)0);}
    }
    JSONArray close(){
        running=false;
        if(input!=null){
            try{input.stop();}catch(IllegalStateException ignored){}
            try{if(worker!=null)worker.join(500);}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
            input.release();
        }
        return worker!=null&&worker.isAlive()?new JSONArray():levels;
    }
}
