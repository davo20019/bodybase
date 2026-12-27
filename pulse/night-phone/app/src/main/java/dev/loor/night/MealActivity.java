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
    private static final int CAMERA=91,PICK=92,VOICE=93,MAX_PHOTOS=4,MAX_NOTE=1000;
    // Four photos have to fit in one upload to the Mac.
    private static final int MAX_BYTES=1050000;
    private record Shot(File file,Bitmap image,String line){}
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Calendar time=Calendar.getInstance();
    private String id=UUID.randomUUID().toString();
    private NightUi u;
    private ImageView preview;
    private LinearLayout thumbs;
    private TextView status,save,date,camera,pick,usual,keep,remove,speak,retry,firstBite;
    private EditText note;
    private boolean busy,sent,waiting;
    private final ArrayList<Shot> shots=new ArrayList<>();
    private int shown;
    private NoteVoice voice;
    private String typed="";
    private File capture(){return new File(new File(getCacheDir(),"meal-camera"),id+".jpg");}
    private File draft(String name){return new File(getCacheDir(),name);}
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
        u.heading(box,"Meal photos",true);
        u.note(box,"BodyReadout matches glucose readings to your first bite. Add up to four photos of one meal: the food, then any nutrition labels.",6);
        status=u.note(box,"",12);status.setTextColor(MINT);status.setAccessibilityLiveRegion(1);
        preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("Meal preview");preview.setBackground(u.round(CARD,18));
        var frame=u.full(12);frame.height=u.dp(210);box.addView(preview,frame);
        thumbs=u.stack(true);box.addView(thumbs,u.full(8));
        remove=button(box,"Remove this photo",false,this::removeShown);
        keep=button(box,"Keep as a usual food",false,this::keepShown);
        camera=button(box,"Take a photo",true,this::camera);
        pick=button(box,"Choose a photo",false,()->{
            try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true),PICK);}
            catch(ActivityNotFoundException e){status.setText("Photo picker unavailable.");}
        });
        usual=button(box,"Add a usual food",false,this::chooseUsual);
        firstBite=u.heading(box,"First bite",false);
        date=button(box,"",false,this::editTime);
        note=new EditText(this);note.setHint("Notes · ingredients, amounts, leftovers");
        note.setHintTextColor(SOFT);note.setTextColor(INK);note.setTextSize(15);
        note.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NOTE)});
        note.setBackground(u.round(CARD,14));u.pad(note,14,16);note.setMaxLines(6);
        note.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        note.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        box.addView(note,u.full(12));
        speak=button(box,"Speak",false,this::speak);
        save=button(box,"Save meal",true,this::save);
        retry=button(box,"Retry Mac sync",false,()->PressureSync.retry(this));
        u.note(box,"Save sends these photos and your notes to the paired Mac over Wi-Fi. Location metadata is removed. The meal agent you connected can read both and may use a cloud provider. Speech becomes text on this phone and the audio is not kept.",16);
        setContentView(scroll);
        if(state!=null){
            id=state.getString("id");time.setTimeInMillis(state.getLong("at"));
            note.setText(state.getString("note"));sent=state.getBoolean("sent");
            sent=sent||MealQueue.contains(this,id)||getSharedPreferences("meals",0).contains(id);
            var names=state.getStringArrayList("photos");
            if(!sent&&names!=null&&!names.isEmpty())restore(names,state.getStringArrayList("lines"));
        }else if(Intent.ACTION_SEND.equals(getIntent().getAction())){
            Object shared=getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
            if(shared instanceof Uri uri&&"content".equals(uri.getScheme()))add(List.of(uri));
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
        boolean granted=results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED;
        if(code==VOICE){
            if(granted)speak();else status.setText("Microphone permission required to speak. You can still type.");
            return;
        }
        if(code==CAMERA&&granted)camera();
        else status.setText("Camera permission required. You can still choose a photo.");
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK){capture().delete();return;}
        if(code==CAMERA)add(List.of(Uri.fromFile(capture())));
        if(code==PICK&&data!=null){
            var chosen=new ArrayList<Uri>();
            ClipData many=data.getClipData();
            if(many!=null)for(int i=0;i<many.getItemCount();i++)chosen.add(many.getItemAt(i).getUri());
            else if(data.getData()!=null)chosen.add(data.getData());
            add(chosen);
        }
    }
    private static Bitmap decode(ImageDecoder.Source src)throws IOException{
        return ImageDecoder.decodeBitmap(src,(decoder,info,s)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            double factor=Math.min(1,1600.0/Math.max(w,h));
            decoder.setTargetSize(Math.max(1,(int)(w*factor)),Math.max(1,(int)(h*factor)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }
    private static byte[] compress(Bitmap b)throws IOException{
        if(Math.min(b.getWidth(),b.getHeight())<32)throw new IOException();
        for(int quality=87;quality>=47;quality-=10){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            if(!b.compress(Bitmap.CompressFormat.JPEG,quality,bytes))throw new IOException();
            if(bytes.size()<=MAX_BYTES)return bytes.toByteArray();
        }
        throw new IOException();
    }
    private void add(List<Uri> uris){
        Uri own=Uri.fromFile(capture());
        int room=MAX_PHOTOS-shots.size();
        var chosen=new ArrayList<Uri>();
        for(Uri uri:uris)if(uri!=null&&("content".equals(uri.getScheme())||uri.equals(own)))chosen.add(uri);
        if(chosen.isEmpty()){status.setText("Select an image in the photo picker.");return;}
        boolean extra=chosen.size()>room;
        var use=List.copyOf(chosen.subList(0,Math.min(room,chosen.size())));
        busy=true;render();status.setText("Preparing preview…");
        io.execute(()->{
            var ready=new ArrayList<Shot>();
            int failed=0;
            for(Uri uri:use){
                File file=draft("meal-"+UUID.randomUUID()+".jpg");
                try{
                    Bitmap b=decode(uri.equals(own)?ImageDecoder.createSource(capture()):ImageDecoder.createSource(getContentResolver(),uri));
                    byte[] bytes=compress(b);
                    try(FileOutputStream out=new FileOutputStream(file)){out.write(bytes);}
                    ready.add(new Shot(file,b,""));
                }catch(Exception e){file.delete();failed++;}
            }
            capture().delete();
            int bad=failed;
            main.post(()->loaded(ready,bad>0?"Couldn’t open "+(bad==1?"one image":bad+" images")+". Choose another photo.":
                extra?"A meal holds up to "+MAX_PHOTOS+" photos. The rest were left out.":"Check the first bite time before saving."));
        });
    }
    private void restore(List<String> names,List<String> lines){
        busy=true;
        io.execute(()->{
            var ready=new ArrayList<Shot>();
            for(int i=0;i<names.size();i++){
                File file=draft(names.get(i));
                try{ready.add(new Shot(file,decode(ImageDecoder.createSource(file)),lines.get(i)));}catch(Exception e){file.delete();}
            }
            main.post(()->loaded(ready,"Check the first bite time before saving."));
        });
    }
    private void loaded(List<Shot> ready,String message){
        if(isDestroyed()){if(isFinishing())for(Shot s:ready)s.file().delete();return;}
        shots.addAll(ready);shown=Math.max(0,shots.size()-1);
        busy=false;render();status.setText(message);
    }
    private void removeShown(){
        if(busy||shots.isEmpty())return;
        Shot gone=shots.remove(shown);gone.file().delete();
        // Take back the line this usual food added, unless it was edited.
        String text=note.getText().toString();
        if(!gone.line().isEmpty()&&text.contains(gone.line()))note.setText(text.replaceFirst(java.util.regex.Pattern.quote(gone.line())+"\\n?","").trim());
        shown=Math.max(0,Math.min(shown,shots.size()-1));render();
    }
    private void chooseUsual(){
        var foods=UsualFoods.all(this);
        if(busy||foods.isEmpty())return;
        String[] options=new String[foods.size()+1];
        for(int i=0;i<foods.size();i++)options[i]=foods.get(i).name();
        options[foods.size()]="Remove a usual food…";
        u.choose("Add a usual food",options,null,-1,k->{
            if(k<foods.size())addUsual(foods.get(k));
            else u.choose("Remove which one?",Arrays.copyOf(options,foods.size()),null,-1,j->{UsualFoods.forget(this,foods.get(j));render();},
                "Meals you already saved don’t change.");
        },"Adds its label photo and one serving to the notes. Change the amount there if you had more or less.");
    }
    private void addUsual(UsualFoods.Food food){
        if(busy||voice!=null||shots.size()>=MAX_PHOTOS)return;
        String line="1 serving of "+food.name()+" (its label is in the photos).";
        busy=true;render();
        io.execute(()->{
            File file=draft("meal-"+UUID.randomUUID()+".jpg");
            try{
                byte[] bytes=UsualFoods.photo(getApplicationContext(),food);
                try(FileOutputStream out=new FileOutputStream(file)){out.write(bytes);}
                Shot shot=new Shot(file,decode(ImageDecoder.createSource(file)),line);
                main.post(()->{
                    if(!isDestroyed()){
                        String text=note.getText().toString().trim();
                        note.setText(text.isEmpty()?line:text+"\n"+line);note.setSelection(note.length());
                    }
                    loaded(List.of(shot),food.name()+" added. Check the amount and the first bite time.");
                });
            }catch(Exception e){file.delete();main.post(()->{busy=false;render();status.setText("Couldn’t open that food. Take a new photo of its label.");});}
        });
    }
    private void keepShown(){
        if(busy||shots.isEmpty())return;
        File source=shots.get(shown).file();
        EditText name=new EditText(this);name.setHint("Name, such as protein drink");name.setSingleLine();
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(UsualFoods.MAX_NAME)});
        new AlertDialog.Builder(this).setTitle("Keep as a usual food")
            .setMessage("Use a clear photo of the nutrition label. It stays on this phone until you add it to a meal.")
            .setView(name).setNegativeButton("Cancel",null).setPositiveButton("Keep",(d,w)->{
                String label=name.getText().toString().trim();
                if(label.isEmpty()){status.setText("Give the food a name to keep it.");return;}
                busy=true;render();
                io.execute(()->{
                    String result;
                    try{
                        UsualFoods.keep(getApplicationContext(),label,java.nio.file.Files.readAllBytes(source.toPath()));
                        result=label+" kept. Next time, tap Add a usual food.";
                    }catch(Exception e){result="Couldn’t keep it. You can have up to "+UsualFoods.MAX+" usual foods.";}
                    String message=result;main.post(()->{busy=false;render();status.setText(message);});
                });
            }).show();
    }
    private void speak(){
        if(voice!=null){voice.stop();return;}
        if(Listen.running){status.setText("Wait until listening ends to speak a note.");return;}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},VOICE);return;
        }
        typed=note.getText().toString().trim();
        try{
            voice=new NoteVoice(this,new NoteVoice.Out(){
                @Override public void words(String text){
                    note.setText(typed.isEmpty()?text:typed+(typed.endsWith(".")?" ":". ")+text);
                    note.setSelection(note.length());
                }
                @Override public void ended(String problem){
                    voice=null;render();
                    status.setText(problem!=null?problem:note.length()>=MAX_NOTE?"The note is full. Check it before saving.":"Check the note. Tap Speak to add more.");
                }
            });
            render();status.setText("Listening… say what you’re eating and how much.");
        }catch(RuntimeException e){voice=null;render();status.setText("Voice notes unavailable. You can still type.");}
    }
    private void quiet(){if(voice!=null){voice.close();voice=null;}}
    private void save(){
        if(sent){finish();return;}
        if(shots.isEmpty()||busy||voice!=null)return;
        long at=time.getTimeInMillis();
        if(at>System.currentTimeMillis()||at<1500000000000L){
            status.setText("Choose a past or current meal time.");return;
        }
        String text=note.getText().toString().trim();
        var files=new ArrayList<File>();for(Shot s:shots)files.add(s.file());
        busy=true;render();
        io.execute(()->{
            try{
                var jpegs=new ArrayList<byte[]>();
                for(File f:files)jpegs.add(java.nio.file.Files.readAllBytes(f.toPath()));
                MealQueue.enqueue(getApplicationContext(),id,at,text,jpegs);
                for(File f:files)f.delete();
                main.post(()->{sent=true;busy=false;shots.clear();preview.setImageDrawable(null);note.setText("");render();});
            }catch(Exception e){main.post(()->{busy=false;render();status.setText("Couldn’t save. Check available storage and try again.");});}
        });
    }
    private void showPhotos(){
        thumbs.removeAllViews();
        thumbs.setVisibility(shots.size()>1?View.VISIBLE:View.GONE);
        if(shots.isEmpty()){preview.setImageDrawable(null);return;}
        preview.setImageBitmap(shots.get(shown).image());
        preview.setContentDescription("Meal photo "+(shown+1)+" of "+shots.size());
        for(int i=0;i<MAX_PHOTOS&&shots.size()>1;i++){
            var lp=new LinearLayout.LayoutParams(0,u.dp(72),1);if(i>0)lp.leftMargin=u.dp(8);
            if(i>=shots.size()){thumbs.addView(new View(this),lp);continue;}
            int index=i;ImageView t=new ImageView(this);
            t.setImageBitmap(shots.get(i).image());t.setScaleType(ImageView.ScaleType.CENTER_CROP);
            t.setBackground(u.round(i==shown?MINT:CARD,12));t.setClipToOutline(true);
            int edge=i==shown?u.dp(3):0;t.setPadding(edge,edge,edge,edge);
            t.setContentDescription("Show photo "+(i+1));t.setSelected(i==shown);
            t.setOnClickListener(v->{shown=index;render();});thumbs.addView(t,lp);
        }
    }
    private void render(){
        boolean ready=!shots.isEmpty(),full=shots.size()>=MAX_PHOTOS;
        showPhotos();
        int pending=MealQueue.pending(this).length;
        var receipts=getSharedPreferences("meals",0);
        boolean ack=receipts.contains(id);
        waiting=pending>0;
        u.set(date,DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(time.getTime()));
        for(View v:new View[]{camera,pick,usual,date,note,speak,firstBite}){v.setVisibility(sent?View.GONE:View.VISIBLE);v.setEnabled(!busy);}
        preview.setVisibility(ready?View.VISIBLE:View.GONE);
        note.setEnabled(!busy&&voice==null);
        if(!NoteVoice.available(this))speak.setVisibility(View.GONE);
        u.set(speak,voice!=null?"Stop":note.length()>0?"Speak more":"Speak");
        u.set(camera,ready?"Take another photo":"Take a photo");
        u.set(pick,ready?"Choose more photos":"Choose photos");
        if(full){camera.setVisibility(View.GONE);pick.setVisibility(View.GONE);usual.setVisibility(View.GONE);}
        if(voice!=null)usual.setEnabled(false);
        if(UsualFoods.all(this).isEmpty())usual.setVisibility(View.GONE);
        keep.setVisibility(ready&&!sent&&shots.get(shown).line().isEmpty()?View.VISIBLE:View.GONE);keep.setEnabled(!busy);
        remove.setVisibility(ready&&!sent?View.VISIBLE:View.GONE);remove.setEnabled(!busy);
        save.setVisibility(ready||sent?View.VISIBLE:View.GONE);save.setEnabled(!busy&&voice==null);save.setAlpha(save.isEnabled()?1f:.5f);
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
    @Override protected void onPause(){
        main.removeCallbacks(tick);
        // The microphone permission prompt pauses this screen before listening starts.
        if(voice!=null){quiet();render();status.setText("Check the note. Tap Speak to add more.");}
        super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle b){
        b.putString("id",id);b.putLong("at",time.getTimeInMillis());b.putBoolean("sent",sent);
        var names=new ArrayList<String>();for(Shot s:shots)names.add(s.file().getName());
        b.putStringArrayList("photos",names);
        var lines=new ArrayList<String>();for(Shot s:shots)lines.add(s.line());b.putStringArrayList("lines",lines);
        b.putString("note",note.getText().toString());super.onSaveInstanceState(b);
    }
    @Override protected void onDestroy(){
        quiet();
        if(isFinishing()){capture().delete();for(Shot s:shots)s.file().delete();}
        super.onDestroy();
    }
}
