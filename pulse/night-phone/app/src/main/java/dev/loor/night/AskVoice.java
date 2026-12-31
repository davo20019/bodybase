package dev.loor.night;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.view.View;
import android.widget.*;
import static dev.loor.night.NightUi.*;

/** One explicit dictation at a time. Partial results replace only the new part of the draft. */
final class AskVoice {
    static final int PERMISSION=117;
    interface Session {void stop();void close();}
    interface Input {
        boolean available();
        Session open(NoteVoice.Out out);
    }
    static Input onDevice(Activity a){
        return new Input(){
            public boolean available(){return NoteVoice.available(a);}
            public Session open(NoteVoice.Out out){return new NoteVoice(a,out,false);}
        };
    }
    private final NightUi ui;
    private final Input input;
    private final EditText draft;
    private final TextView status;
    private final ImageView mic;
    private final Runnable update;
    private final Runnable timeout=()->finish("Dictation stopped. Review your question before sending.");
    private Session session;
    private boolean waiting;
    private int generation;

    AskVoice(NightUi ui,Input input,EditText draft,TextView status,ImageView mic,Runnable update){
        this.ui=ui;this.input=input;this.draft=draft;this.status=status;this.mic=mic;this.update=update;
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
    }
    boolean active(){return session!=null;}
    boolean requesting(){return waiting;}
    private void message(String text){
        status.setText(text);
        status.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
    }
    void permission(boolean granted){
        if(!waiting)return;
        waiting=false;
        if(granted)tap();
        else message("Microphone access is off. Allow it in Android settings or type a question.");
    }
    void tap(){
        if(waiting)return;
        if(active()){
            message("Finishing dictation…");
            try{session.stop();}catch(RuntimeException e){finish("Dictation stopped. Check your draft.");}
            return;
        }
        if(Listen.running){message("Sleep listening is active. Type your question instead.");return;}
        if(draft.length()>=300){message("Your question is full. Shorten it to add more.");return;}
        try{
            if(!input.available()){message("On-device dictation is unavailable. You can still type.");return;}
            if(ui.a.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
                waiting=true;
                ui.a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},PERMISSION);
                return;
            }
            int id=++generation;
            String typed=draft.getText().toString();
            String prefix=typed.isBlank()?"":typed.stripTrailing()+" ";
            session=input.open(new NoteVoice.Out(){
                public void words(String text){
                    if(id!=generation)return;
                    draft.setText(prefix+text);
                    draft.setSelection(draft.length());
                }
                public void ended(String problem){
                    if(id!=generation)return;
                    finish(problem!=null?problem:draft.length()>=300?"Question limit reached. Review before sending.":
                        "Review your question, then tap Send.");
                }
            });
            mic.setImageResource(R.drawable.ic_stop);
            mic.setColorFilter(STOP);
            mic.setContentDescription("Stop dictation");
            draft.setEnabled(false);
            message("Listening on this phone… Tap stop when finished.");
            mic.postDelayed(timeout,45000);
            update.run();
        }catch(RuntimeException e){finish("Couldn’t start dictation. You can still type.");}
    }
    void cancel(){finish("");}
    private void finish(String text){
        generation++;
        waiting=false;
        mic.removeCallbacks(timeout);
        if(session!=null){session.close();session=null;}
        mic.setImageResource(R.drawable.ic_mic);
        mic.setColorFilter(ACCENT);
        mic.setContentDescription("Dictate question");
        draft.setEnabled(true);
        message(text);
        update.run();
    }
}
