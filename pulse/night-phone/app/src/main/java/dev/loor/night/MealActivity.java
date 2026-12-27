package dev.loor.night;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;
import static dev.loor.night.NightUi.*;

@SuppressWarnings("deprecation")
public final class MealActivity extends Activity {
    private static final int CAMERA=91,PICK=92;
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Calendar time=Calendar.getInstance();
    private String id=UUID.randomUUID().toString();
    private NightUi u;
    private ImageView preview;
    private TextView status,save,date,camera,pick,retry,firstBite;
    private EditText note;
    private boolean busy,sent,waiting;
    private byte[] photo;
    private File capture(){return new File(new File(getCacheDir(),"meal-camera"),id+".jpg");}
    private File draft(){return new File(getCacheDir(),"meal-"+id+".jpg");}
    private TextView button(LinearLayout box,String label,boolean primary,Runnable click){
        TextView b=u.button(label,0,primary);
        box.addView(b,u.full(10));b.setOnClickListener(v->click.run());return b;
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        ScrollView scroll=new ScrollView(this);u.insets(scroll);
        LinearLayout box=u.stack(false);u.pad(box,22,16);scroll.addView(box);
        TextView back=u.text("‹   Back",16,MINT,true);back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(u.dp(46));back.setOnClickListener(v->finish());box.addView(back,u.full(0));
        u.heading(box,"Meal photo",true);
        u.note(box,"BodyReadout matches glucose readings to your first bite. Add food details on your Mac or let a connected agent estimate them.",6);
        status=u.note(box,"",12);status.setTextColor(MINT);status.setAccessibilityLiveRegion(1);
        preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("Meal preview");preview.setBackground(u.round(CARD,18));
        var frame=u.full(12);frame.height=u.dp(210);box.addView(preview,frame);
        camera=button(box,"Take a photo",true,this::camera);
        pick=button(box,"Choose a photo",false,()->{
            try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),PICK);}
            catch(ActivityNotFoundException e){status.setText("Photo picker unavailable.");}
        });
        firstBite=u.heading(box,"First bite",false);
        date=button(box,"",false,this::editTime);
        note=new EditText(this);note.setHint("Optional notes · ingredients, portions, leftovers");
        note.setHintTextColor(SOFT);note.setTextColor(INK);note.setTextSize(15);
        note.setFilters(new InputFilter[]{new InputFilter.LengthFilter(400)});
        note.setBackground(u.round(CARD,14));u.pad(note,14,16);note.setMaxLines(4);
        note.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        note.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        box.addView(note,u.full(12));
        save=button(box,"Save meal",true,this::save);
        retry=button(box,"Retry Mac sync",false,()->PressureSync.retry(this));
        u.note(box,"Save sends this photo and your notes to the paired Mac over Wi-Fi. Location metadata is removed. Authorized meal agents can access pending photos and may use a cloud provider. Notes stay private.",16);
        setContentView(scroll);
        if(state!=null){
            id=state.getString("id");time.setTimeInMillis(state.getLong("at"));
            note.setText(state.getString("note"));sent=state.getBoolean("sent");
            sent=sent||MealQueue.contains(this,id)||getSharedPreferences("meals",0).contains(id);
            if(!sent&&draft().exists())load(null);
        }else if(Intent.ACTION_SEND.equals(getIntent().getAction())){
            Object shared=getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
            if(shared instanceof Uri uri&&"content".equals(uri.getScheme()))load(uri);
        }
        render();
    }
    private void editTime(){
        Calendar temp=(Calendar)time.clone();
        new DatePickerDialog(this,(d,y,m,day)->{
            temp.set(y,m,day);
            new TimePickerDialog(this,(t,h,min)->{
                temp.set(Calendar.HOUR_OF_DAY,h);temp.set(Calendar.MINUTE,min);temp.set(Calendar.SECOND,0);
                time.setTimeInMillis(temp.getTimeInMillis());render();
            },time.get(Calendar.HOUR_OF_DAY),time.get(Calendar.MINUTE),
                android.text.format.DateFormat.is24HourFormat(this)).show();
        },time.get(Calendar.YEAR),time.get(Calendar.MONTH),time.get(Calendar.DAY_OF_MONTH)).show();
    }
    private void camera(){
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            if(Listen.running){status.setText("Wait until listening ends to allow camera access.");return;}
            requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA);return;
        }
        try{
            File dst=capture();dst.getParentFile().mkdirs();dst.delete();
            Uri uri=FileProvider.getUriForFile(this,getPackageName()+".mealcamera",dst);
            Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT,uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri("Meal",uri));
            startActivityForResult(i,CAMERA);
        }catch(RuntimeException e){status.setText("Camera unavailable. Choose a photo instead.");}
    }
    @Override public void onRequestPermissionsResult(int code,String[] perms,int[] results){
        super.onRequestPermissionsResult(code,perms,results);
        if(code==CAMERA&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)camera();
        else status.setText("Camera permission required. You can still choose a photo.");
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK){capture().delete();return;}
        if(code==CAMERA)load(Uri.fromFile(capture()));
        if(code==PICK&&data!=null)load(data.getData());
    }
    private void load(Uri uri){
        if(uri!=null&&!"content".equals(uri.getScheme())&&!uri.equals(Uri.fromFile(capture()))){
            status.setText("Select an image in the photo picker.");return;
        }
        busy=true;render();status.setText("Preparing preview…");
        io.execute(()->{
            try{
                ImageDecoder.Source src=uri==null?ImageDecoder.createSource(draft()):
                        uri.equals(Uri.fromFile(capture()))?ImageDecoder.createSource(capture()):
                        ImageDecoder.createSource(getContentResolver(),uri);
                Bitmap b=ImageDecoder.decodeBitmap(src,(decoder,info,s)->{
                    int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                    double factor=Math.min(1,1280.0/Math.max(w,h));
                    decoder.setTargetSize((int)(w*factor),(int)(h*factor));
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                if(Math.min(b.getWidth(),b.getHeight())<32||!b.compress(Bitmap.CompressFormat.JPEG,87,bytes)
                        ||bytes.size()>2200000)throw new IOException();
                try(FileOutputStream out=new FileOutputStream(draft())){bytes.writeTo(out);}
                main.post(()->{
                    if(isDestroyed()){if(isFinishing())draft().delete();return;}
                    photo=bytes.toByteArray();preview.setImageBitmap(b);
                    busy=false;render();status.setText("Check the first bite time before saving.");
                });
            }catch(Exception e){main.post(()->{busy=false;render();status.setText("Couldn’t open this image. Choose another photo.");});}
            finally{capture().delete();}
        });
    }
    private void save(){
        if(sent){finish();return;}
        if(photo==null||busy)return;
        long at=time.getTimeInMillis();
        if(at>System.currentTimeMillis()||at<1500000000000L){
            status.setText("Choose a past or current meal time.");return;
        }
        String text=note.getText().toString().trim();busy=true;render();
        io.execute(()->{
            try{
                MealQueue.enqueue(getApplicationContext(),id,at,text,photo);
                draft().delete();
                main.post(()->{sent=true;busy=false;photo=null;preview.setImageDrawable(null);note.setText("");render();});
            }catch(Exception e){main.post(()->{busy=false;render();status.setText("Couldn’t save. Check available storage and try again.");});}
        });
    }
    private void render(){
        boolean ready=photo!=null;
        int pending=MealQueue.pending(this).length;
        var receipts=getSharedPreferences("meals",0);
        boolean ack=receipts.contains(id);
        waiting=pending>0;
        u.set(date,DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(time.getTime()));
        for(View v:new View[]{camera,pick,date,note,firstBite}){v.setVisibility(sent?View.GONE:View.VISIBLE);v.setEnabled(!busy);}
        preview.setVisibility(ready?View.VISIBLE:View.GONE);
        u.set(camera,ready?"Retake photo":"Take a photo");
        save.setVisibility(ready||sent?View.VISIBLE:View.GONE);save.setEnabled(!busy);
        u.set(save,sent?"Done":"Save meal");
        retry.setVisibility(pending>0?View.VISIBLE:View.GONE);
        if(sent)status.setText(ack?"Saved on Mac · Open Meals to review":"Saved on phone · Waiting for Mac");
        else if(!busy&&!ready&&pending>0)status.setText(pending+" waiting for Mac");
        else if(!busy&&!ready&&!getSharedPreferences("mac",0).contains("token"))status.setText("Pair your Mac from Tonight to sync.");
        else if(!busy&&!ready&&receipts.contains("last"))status.setText("Last meal saved on Mac · "+
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(receipts.getLong("last",0))));
    }
    private final Runnable tick=new Runnable(){
        public void run(){if(sent||waiting)render();main.postDelayed(this,1500);}
    };
    @Override protected void onResume(){super.onResume();PressureSync.retry(this);main.post(tick);}
    @Override protected void onPause(){main.removeCallbacks(tick);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle b){
        b.putString("id",id);b.putLong("at",time.getTimeInMillis());b.putBoolean("sent",sent);
        b.putString("note",note.getText().toString());super.onSaveInstanceState(b);
    }
    @Override protected void onDestroy(){
        if(isFinishing()){capture().delete();draft().delete();}
        super.onDestroy();
    }
}
