package dev.loor.night;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.Toast;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

/** In-app scan only. Never hand the trust anchor to another app or accept external intents. */
@SuppressWarnings("deprecation")
public final class PairScan extends Activity implements SurfaceHolder.Callback {
    private Camera camera;
    private SurfaceHolder surface;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        SurfaceView preview=new SurfaceView(this);
        preview.getHolder().addCallback(this);
        setContentView(preview);
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA},1);
    }
    @Override public void onRequestPermissionsResult(int id,String[] names,int[] results){
        super.onRequestPermissionsResult(id,names,results);
        if(results.length==0||results[0]!=PackageManager.PERMISSION_GRANTED)finish();
        else open();
    }
    @Override public void surfaceCreated(SurfaceHolder h){surface=h;open();}
    @Override public void surfaceChanged(SurfaceHolder h,int format,int width,int height){}
    @Override public void surfaceDestroyed(SurfaceHolder h){surface=null;close();}
    @Override protected void onPause(){close();super.onPause();}
    @Override protected void onResume(){super.onResume();open();}
    private void close(){
        if(camera!=null){camera.setPreviewCallback(null);camera.release();camera=null;}
    }
    private void open(){
        if(surface==null||camera!=null||checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)return;
        try{
            camera=Camera.open();
            Camera.Parameters params=camera.getParameters();
            if(params.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)){
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                camera.setParameters(params);
            }
            camera.setDisplayOrientation(90);
            camera.setPreviewDisplay(surface);
            camera.startPreview();
            camera.setOneShotPreviewCallback(this::decode);
        }catch(Exception e){
            Toast.makeText(this,"Camera unavailable",Toast.LENGTH_LONG).show();close();finish();
        }
    }
    private void decode(byte[] frame,Camera source){
        if(camera!=source)return;
        Camera.Size size=source.getParameters().getPreviewSize();
        new Thread(()->{
            try{
                var image=new PlanarYUVLuminanceSource(frame,size.width,size.height,0,0,size.width,size.height,false);
                String text=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
                ReceiverCode.parse(text);
                runOnUiThread(()->{
                    if(camera!=source)return;
                    setResult(RESULT_OK,new Intent().putExtra("receiver",text));
                    close();finish();
                });
            }catch(Exception e){
                runOnUiThread(()->{if(camera==source)camera.setOneShotPreviewCallback(this::decode);});
            }
        }).start();
    }
}
