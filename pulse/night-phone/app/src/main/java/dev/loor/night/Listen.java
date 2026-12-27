package dev.loor.night;
import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import org.tensorflow.lite.Interpreter;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.util.*;

public final class Listen extends Service {
    static volatile boolean running;
    static volatile long since;
    static volatile String message="Ready to start";
    static volatile int good,missing;
    static volatile int audioMode,retention;
    static volatile ReplayUpload upload;
    static volatile boolean finishing;
    volatile boolean stop;
    private volatile boolean lowBattery;
    private boolean watchingPower;
    private final BroadcastReceiver power=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent status){
            lowBattery=ListenPolicy.lowBattery(status);
        }
    };
    PowerManager.WakeLock lock;
    public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null || "stop".equals(i.getAction())){stop=true;if(!running)stopSelf();return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        ListenPolicy session=new ListenPolicy(i.getIntExtra("audio",0),i.getIntExtra("days",7));
        retention=session.days;
        audioMode=session.mode;
        finishing=false;upload=null;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("night","Night listening",NotificationManager.IMPORTANCE_LOW));
        PendingIntent end=PendingIntent.getService(this,1,new Intent(this,Listen.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(2,new Notification.Builder(this,"night").setContentTitle("Pulse Night · listening")
            .setContentText(audioMode==0?"Scores only. No audio saved.":audioMode==1?"Saving snoring clips to Mac":"Saving full audio to Mac")
            .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setOngoing(true).addAction(new Notification.Action.Builder(null,"Stop",end).build()).build());
        // The sticky broadcast supplies a single consistent snapshot, then changes
        // including an unplug at the same percentage. No per-window battery polling.
        Intent battery=registerReceiver(power,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        watchingPower=true;
        lowBattery=ListenPolicy.lowBattery(battery);
        if(lowBattery){
            message="Battery low · Start charging to listen";
            stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY;
        }
        since=SystemClock.elapsedRealtime();running=true;stop=false;message="Checking microphone";good=missing=0;
        lock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PulseNight:Sound");
        lock.acquire(12*3600000L);
        if(i.getBooleanExtra("watch",false))WatchControl.start(this);
        else WatchControl.status="";
        new Thread(this::listen,"Night classifier").start();
        return START_NOT_STICKY;
    }
    private void listen(){
        AudioRecord rec=null;
        JSONArray batch=new JSONArray();
        String session=UUID.randomUUID().toString();
        if(audioMode!=0)upload=new ReplayUpload(this,session,retention);
        ClipBuffer clips=upload==null?null:new ClipBuffer(audioMode==2,upload);
        int index=0;
        long start=SystemClock.elapsedRealtime();
        try{
            byte[] bytes;
            try(InputStream is=getAssets().open("yamnet.tflite");ByteArrayOutputStream os=new ByteArrayOutputStream()){
                byte[] chunk=new byte[16384];int got;
                while((got=is.read(chunk))!=-1)os.write(chunk,0,got);
                bytes=os.toByteArray();
            }
            ByteBuffer buf=ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
            buf.put(bytes);buf.rewind();
            try(Interpreter model=new Interpreter(buf,new Interpreter.Options().setNumThreads(2))){
                int n=model.getInputTensor(0).numElements();
                if(n!=15600||model.getOutputTensor(0).numElements()!=521)throw new IOException("Model dimensions");
                float[] samples=new float[n];short[] pcm=new short[n];
                float[][] prob=new float[1][521];
                if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                    throw new SecurityException("Microphone permission required");
                rec=new AudioRecord(MediaRecorder.AudioSource.MIC,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(128000,AudioRecord.getMinBufferSize(16000,16,2)*4));
                rec.startRecording();
                if(rec.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IOException("Input unavailable");
                long previous=0;
                while(!stop && !lowBattery && SystemClock.elapsedRealtime()-start<12*3600000L){
                    int pos=0;
                    while(pos<n){
                        int amount=rec.read(pcm,pos,n-pos,AudioRecord.READ_BLOCKING);
                        if(amount<=0)throw new IOException("Input stopped");
                        pos+=amount;
                    }
                    if(stop||lowBattery)break;
                    long ts=System.currentTimeMillis()-975;
                    if(previous>0 && Math.abs(ts-previous-975)<400)ts=previous+975;
                    previous=ts;
                    int max=0;
                    for(int j=0;j<n;j++){max=Math.max(max,Math.abs((int)pcm[j]));samples[j]=pcm[j]/32768f;}
                    AudioRecordingConfiguration config=rec.getActiveRecordingConfiguration();
                    boolean valid=max>0 && (config==null || !config.isClientSilenced());
                    JSONArray frame=new JSONArray().put(ts);
                    if(valid){
                        model.run(samples,prob);
                        // YAMNet embedded labels, zero based. Preserve model scores, no clinical interpretation.
                        for(int k:new int[]{38,42,36})frame.put(Math.round(prob[0][k]*10000));
                        good++;message="Listening";
                    }else{missing++;message="Mic unavailable · check other apps";}
                    if(clips!=null)clips.accept(ts,valid?pcm:null,valid&&frame.getInt(1)>=5000);
                    batch.put(frame);
                    if(batch.length()>=(index==0?3:15)){
                        persist(session,index++,batch);
                        batch=new JSONArray();
                    }
                }
            }
            message=lowBattery?"Stopped at low battery · Start charging to listen":"Listening stopped";
        }catch(Exception|LinkageError e){message="Stopped · "+e.getClass().getSimpleName();android.util.Log.e("PulseNight","Audio start or capture failed",e);}
        finally{
            if(rec!=null)rec.release();
            finishing=true;
            WatchControl.stop(this);
            try{if(batch.length()>0)persist(session,index,batch);}catch(Exception e){message="Storage unavailable";}
            if(clips!=null){
                clips.finish();
                String reason=message;message="Microphone off · finishing upload";
                upload.finish();message=reason;
            }
            new Handler(getMainLooper()).post(()->{running=false;finishing=false;audioMode=0;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        }
    }
    private void persist(String id,int index,JSONArray frames)throws Exception{
        Push.save(this,new JSONObject().put("id",id).put("part",index).put("frames",frames).toString());
    }
    @Override public void onDestroy(){
        stop=true;
        if(watchingPower)unregisterReceiver(power);
        if(lock!=null&&lock.isHeld())lock.release();
        super.onDestroy();
    }
}
