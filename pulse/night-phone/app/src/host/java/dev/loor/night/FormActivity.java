package dev.loor.night;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.*;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

/** Explicit foreground camera session. No video output, archive or network transfer. */
public final class FormActivity extends ComponentActivity {
    private FormMotion motion=new FormMotion();
    private PoseDetector detector;
    private PreviewView view;
    private TextView summary,hint,count,use,flip;
    private boolean front=true;
    private ProcessCameraProvider provider;
    private String exercise;
    private int generation;
    private boolean visible;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        exercise=getIntent().getStringExtra("exercise");
        var ui=new NightUi(this);
        var root=ui.stack(false);ui.insets(root);setContentView(root);
        flip=ui.text("Flip camera",NightUi.BODY,NightUi.ACCENT,true);
        flip.setGravity(Gravity.CENTER);flip.setMinHeight(ui.dp(48));flip.setPadding(ui.dp(12),0,ui.dp(12),0);
        ui.ripple(flip,Color.TRANSPARENT,24);ui.asButton(flip);flip.setVisibility(View.GONE);
        flip.setOnClickListener(v->{front=!front;reset();bind();});
        summary=(TextView)ui.topBar(root,"Form check",flip,null).getChildAt(1);
        view=new PreviewView(this);view.setScaleType(PreviewView.ScaleType.FIT_CENTER);
        view.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        var stage=new FrameLayout(this);stage.addView(view,new FrameLayout.LayoutParams(-1,-1));
        // Large enough to read from where the exercise is done. Opaque, so contrast never depends on the picture.
        count=ui.text("0",120,NightUi.INK,true);count.setGravity(Gravity.CENTER);
        count.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,120);count.setFontFeatureSettings("tnum");
        count.setMinWidth(ui.dp(132));ui.pad(count,20,8);count.setBackground(ui.round(NightUi.BG,24));
        var place=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END);
        place.topMargin=ui.dp(12);place.rightMargin=ui.dp(12);
        count.setContentDescription("0 reps");count.setVisibility(View.GONE);stage.addView(count,place);
        root.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
        var controls=ui.stack(false);ui.pad(controls,16,10);root.addView(controls,ui.full(0));
        hint=ui.text(motion.cue,20,NightUi.INK,true);controls.addView(hint,ui.full(0));hint.setMinLines(2);hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.note(controls,"Estimates only. Video isn’t saved.",4);
        var row=ui.stack(true);controls.addView(row,ui.full(8));
        var reset=ui.button("Reset",false);row.addView(reset);
        use=ui.button("Use count",true);use.setEnabled(false);use.setAlpha(.45f);
        var lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=ui.dp(10);row.addView(use,lp);
        reset.setOnClickListener(v->reset());
        use.setOnClickListener(v->{
            if(!matches())return;
            setResult(RESULT_OK,new Intent().putExtra("key",getIntent().getStringExtra("key"))
                .putExtra("reps",motion.reps));finish();
        });
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_SECURE);
        if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)open();
        else requestPermissions(new String[]{Manifest.permission.CAMERA},70);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code==70 && grants.length>0 && grants[0]==PackageManager.PERMISSION_GRANTED)open();
        else hint.setText("Camera access is off. Count by hand or on your watch.");
    }
    private void reset(){generation++;motion=new FormMotion();render();}
    private void open(){
        var future=ProcessCameraProvider.getInstance(this);
        future.addListener(()->{
            if(isDestroyed()||isFinishing())return;
            try{
                provider=future.get();
                detector=PoseDetection.getClient(new PoseDetectorOptions.Builder()
                    .setDetectorMode(PoseDetectorOptions.STREAM_MODE).build());
                boolean selfie=provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA);
                front=selfie;
                flip.setVisibility(selfie&&provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)?View.VISIBLE:View.GONE);
                bind();
            }catch(Exception e){unavailable();}
        },getMainExecutor());
    }
    private void bind(){
        if(provider==null||isDestroyed()||isFinishing())return;
        try{
            provider.unbindAll();
            Preview preview=new Preview.Builder().build();
            preview.setSurfaceProvider(view.getSurfaceProvider());
            ImageAnalysis frames=new ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build();
            frames.setAnalyzer(getMainExecutor(),this::analyze);
            provider.bindToLifecycle(this,front?CameraSelector.DEFAULT_FRONT_CAMERA:CameraSelector.DEFAULT_BACK_CAMERA,preview,frames);
            flip.setContentDescription(front?"Flip camera. Front camera on":"Flip camera. Back camera on");
        }catch(Exception e){unavailable();}
    }
    private void unavailable(){hint.setText("Camera unavailable. Enter reps by hand.");}
    @androidx.camera.core.ExperimentalGetImage
    private void analyze(ImageProxy frame){
        if(!visible||frame.getImage()==null){frame.close();return;}
        int id=generation;
        long time=frame.getImageInfo().getTimestamp()/1000000;
        try{
            var input=InputImage.fromMediaImage(frame.getImage(),frame.getImageInfo().getRotationDegrees());
            detector.process(input).addOnCompleteListener(getMainExecutor(),task->{
                try{
                    if(!visible||generation!=id)return;
                    motion.frame(time,task.isSuccessful()?points(task.getResult()):null);
                    render();
                }finally{frame.close();}
            });
        }catch(RuntimeException e){frame.close();motion.lost();render();}
    }
    private static FormMotion.Point point(Pose p,int part){
        PoseLandmark l=p.getPoseLandmark(part);
        if(l==null||l.getInFrameLikelihood()<.7f)return null;
        return new FormMotion.Point(l.getPosition().x,l.getPosition().y);
    }
    private static FormMotion.Frame points(Pose p){
        // ML Kit numbers left/right joint pairs consecutively.
        for(int side=0;side<=1;side++){
            var s=point(p,PoseLandmark.LEFT_SHOULDER+side);
            var h=point(p,PoseLandmark.LEFT_HIP+side);
            var k=point(p,PoseLandmark.LEFT_KNEE+side);
            var a=point(p,PoseLandmark.LEFT_ANKLE+side);
            if(s!=null&&h!=null&&k!=null&&a!=null)return new FormMotion.Frame(s,h,k,a,
                point(p,PoseLandmark.RIGHT_ANKLE-side),point(p,PoseLandmark.LEFT_WRIST+side));
        }
        return null;
    }
    private boolean matches(){return motion.detected!=null && motion.detected.fits(exercise) && motion.reps<=600;}
    private void render(){
        use.setEnabled(matches());use.setAlpha(matches()?1f:.45f);
        String label=motion.detected==null?"Form check":motion.detected.label;
        if(!label.contentEquals(summary.getText()))summary.setText(label);
        String reps=Integer.toString(motion.reps);
        count.setVisibility(motion.detected==null?View.GONE:View.VISIBLE);
        if(!reps.contentEquals(count.getText())){
            count.setText(reps);count.setContentDescription(reps+(motion.reps==1?" rep":" reps"));
            if(motion.reps>0)count.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        }
        String cue=motion.detected!=null&&!matches()?"Different exercise. Reset or enter reps by hand.":motion.cue;
        if(!cue.contentEquals(hint.getText()))hint.setText(cue);
    }
    @Override protected void onResume(){super.onResume();visible=true;}
    @Override protected void onPause(){visible=false;generation++;motion.lost();super.onPause();}
    @Override protected void onDestroy(){
        if(provider!=null)provider.unbindAll();
        if(detector!=null)detector.close();
        super.onDestroy();
    }
}
