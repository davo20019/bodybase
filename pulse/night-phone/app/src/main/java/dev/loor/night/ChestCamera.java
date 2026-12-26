package dev.loor.night;

import android.graphics.*;
import android.hardware.Camera;
import android.view.TextureView;
import java.io.IOException;
import java.util.Comparator;

/** Front preview only. No recorder, still image or file output. */
@SuppressWarnings("deprecation")
final class ChestCamera {
    private Camera camera;
    private ChestFlow flow;
    interface Sink {void frame(long ms,Integer velocity);}
    void open(TextureView preview,Sink sink,Runnable error)throws IOException{
        Camera.CameraInfo info=new Camera.CameraInfo();
        int id=0;
        for(;id<Camera.getNumberOfCameras();id++){
            Camera.getCameraInfo(id,info);
            if(info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT)break;
        }
        if(id==Camera.getNumberOfCameras())throw new IOException();
        Camera c=camera=Camera.open(id);
        c.setErrorCallback((code,source)->{if(source==camera)error.run();});
        Camera.Parameters params=c.getParameters();
        Camera.Size size=params.getSupportedPreviewSizes().stream().min(
            Comparator.comparingInt(s->Math.abs(s.width-640)+Math.abs(s.height-480))).orElseThrow();
        params.setPreviewSize(size.width,size.height);
        params.setPreviewFormat(ImageFormat.NV21);
        c.setParameters(params);
        c.setDisplayOrientation((360-info.orientation)%360);
        boolean side=info.orientation%180!=0;
        float ratio=side?(float)size.height/size.width:(float)size.width/size.height;
        Matrix m=new Matrix();
        float factor=ratio*preview.getHeight()/preview.getWidth();
        m.setScale(Math.min(1,factor),Math.min(1,1/factor),preview.getWidth()/2f,preview.getHeight()/2f);
        preview.setTransform(m);
        flow=new ChestFlow(size.width,size.height,info.orientation);
        c.setPreviewTexture(preview.getSurfaceTexture());
        for(int i=0;i<3;i++)c.addCallbackBuffer(new byte[size.width*size.height*3/2]);
        c.setPreviewCallbackWithBuffer((data,source)->{
            if(camera!=source)return;
            if(data==null){error.run();return;}
            long ms=android.os.SystemClock.elapsedRealtime();
            sink.frame(ms,flow.sample(data,ms));
            if(camera==source)c.addCallbackBuffer(data);
        });
        c.startPreview();
    }
    void close(){
        Camera old=camera;camera=null;
        if(old!=null){
            try{old.setPreviewCallbackWithBuffer(null);old.stopPreview();}
            catch(RuntimeException ignored){}finally{old.release();}
        }
        if(flow!=null)flow.clear();
    }
}
