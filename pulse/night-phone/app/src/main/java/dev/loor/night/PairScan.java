package dev.loor.night;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.os.Bundle;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

/** In-app scan only. Never hand the trust anchor to another app or accept external intents. */
@SuppressWarnings("deprecation")
public final class PairScan extends Activity implements SurfaceHolder.Callback {
    private Camera camera;
    private SurfaceHolder surface;
    private NightUi ui;
    private View frame;
    private TextView message,torch;
    private boolean lit;
    private String rejected;
    private final Runnable clear=()->{rejected=null;message.setText("");message.setVisibility(View.GONE);tint(Color.WHITE);};

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        SurfaceView preview=new SurfaceView(this);
        preview.getHolder().addCallback(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        boolean watch=getIntent().getBooleanExtra("watch",false);
        ui=new NightUi(this);
        var root=ui.stack(false);ui.insets(root);
        torch=ui.text("Light",NightUi.BODY,NightUi.ACCENT,true);torch.setGravity(Gravity.CENTER);
        torch.setMinHeight(ui.dp(48));torch.setMinWidth(ui.dp(64));ui.pad(torch,12,0);
        ui.ripple(torch,Color.TRANSPARENT,24);ui.asButton(torch);torch.setVisibility(View.INVISIBLE);
        torch.setOnClickListener(v->light(!lit));
        var help=ui.info("the code",watch?"On the watch, choose Pair phone or Switch to phone to show it. After the scan, confirm on the watch."
            :"Your computer also shows eight digits. You type those next.");
        ui.topBar(root,watch?"Scan watch code":"Scan computer code",ui.beside(torch,help),null);
        var stage=new FrameLayout(this);
        stage.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        frame=new View(this);tint(Color.WHITE);
        int side=ui.dp(Math.min(260,getResources().getConfiguration().screenWidthDp-80));
        stage.addView(frame,new FrameLayout.LayoutParams(side,side,Gravity.CENTER));
        message=ui.text("",NightUi.BODY,NightUi.INK,true);message.setGravity(Gravity.CENTER);
        ui.pad(message,16,12);message.setBackground(ui.round(NightUi.CARD,16));message.setVisibility(View.GONE);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var place=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        place.setMargins(ui.dp(20),0,ui.dp(20),ui.dp(24));stage.addView(message,place);
        root.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA},1);
    }
    @Override public void onRequestPermissionsResult(int id,String[] names,int[] results){
        super.onRequestPermissionsResult(id,names,results);
        if(results.length==0||results[0]!=PackageManager.PERMISSION_GRANTED){
            Toast.makeText(this,"Allow camera access to scan the code",Toast.LENGTH_LONG).show();
            finish();
        }
        else open();
    }
    @Override public void surfaceCreated(SurfaceHolder h){surface=h;open();}
    @Override public void surfaceChanged(SurfaceHolder h,int format,int width,int height){}
    @Override public void surfaceDestroyed(SurfaceHolder h){surface=null;close();}
    @Override protected void onPause(){close();super.onPause();}
    @Override protected void onResume(){super.onResume();open();}
    /** White over a dark outline, so the frame shows on any picture. */
    private void tint(int color){
        var line=ui.round(Color.TRANSPARENT,24);line.setStroke(ui.dp(4),color);
        var shade=ui.round(Color.TRANSPARENT,24);shade.setStroke(ui.dp(7),0x99000000);
        frame.setBackground(shade);frame.setForeground(line);
    }
    private void light(boolean on){
        if(camera==null)return;
        try{
            var params=camera.getParameters();
            params.setFlashMode(on?Camera.Parameters.FLASH_MODE_TORCH:Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(params);lit=on;
        }catch(RuntimeException ignored){}
        torch.setText(lit?"Light on":"Light");
    }
    private void close(){
        lit=false;torch.setText("Light");message.removeCallbacks(clear);clear.run();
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
            var flash=params.getSupportedFlashModes();
            torch.setVisibility(flash!=null&&flash.contains(Camera.Parameters.FLASH_MODE_TORCH)?View.VISIBLE:View.INVISIBLE);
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
        boolean watch=getIntent().getBooleanExtra("watch",false);
        new Thread(()->{
            String text=null;
            boolean valid=false;
            try{
                var image=new PlanarYUVLuminanceSource(frame,size.width,size.height,0,0,size.width,size.height,false);
                text=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
                if(watch)valid=dev.loor.brand.WatchInvitation.accepts(text);
                else{ReceiverCode.parse(text);valid=true;}
            }catch(Exception ignored){}
            String found=text;
            boolean accepted=valid;
            runOnUiThread(()->{
                if(camera!=source)return;
                if(accepted){
                    this.frame.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                    setResult(RESULT_OK,new Intent().putExtra("receiver",found));
                    close();finish();return;
                }
                if(found!=null)reject(found,watch);
                camera.setOneShotPreviewCallback(this::decode);
            });
        }).start();
    }
    /** Says why a readable code was refused. Nothing from the code itself is shown. */
    private void reject(String text,boolean watch){
        message.removeCallbacks(clear);message.postDelayed(clear,2500);
        if(text.equals(rejected))return;
        rejected=text;
        boolean computers=text.startsWith("bodybase-pair-v1\n"),watches=dev.loor.brand.WatchInvitation.accepts(text);
        message.setText(watch&&computers?"That’s the computer’s code. Scan the one on your watch."
            :!watch&&watches?"That’s the watch’s code. Scan the one on your computer."
            :computers?"This code can’t be used. Show a new one.":"Not a BodyReadout code");
        message.setVisibility(View.VISIBLE);tint(NightUi.WARN);
        frame.performHapticFeedback(HapticFeedbackConstants.REJECT);
    }
}
