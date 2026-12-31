package dev.loor.night;

import android.app.*;
import android.content.Intent;
import android.view.*;
import android.view.inspector.WindowInspector;
import android.widget.*;
import com.google.mlkit.genai.common.FeatureStatus;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;

/** Run GuestChecks with -e nano true on the isolated guestcheck package. No real model or user records. */
final class NanoChecks implements ReportFinder.Model {
    private final Instrumentation test;
    private volatile int status=FeatureStatus.DOWNLOADABLE,calls,selections,downloads;
    private volatile boolean wifi,delay;
    private final java.util.concurrent.CountDownLatch finishDownload=new java.util.concurrent.CountDownLatch(1);
    private volatile String answer,prompt;
    private static final class Speech implements AskVoice.Input,AskVoice.Session {
        NoteVoice.Out out;
        boolean closed,available=true;
        public boolean available(){return available;}
        public AskVoice.Session open(NoteVoice.Out listener){out=listener;closed=false;return this;}
        public void stop(){out.ended(null);}
        public void close(){closed=true;}
    }
    private final Speech speech=new Speech();
    private ReportFinder finder;
    private NightUi.Row setting,today;
    private TextView setup;
    NanoChecks(Instrumentation test){this.test=test;}
    @Override public int status(){calls++;return status;}
    @Override public void download(java.util.function.IntConsumer percent)throws Exception{
        if(!wifi)throw new AssertionError("Download without Wi-Fi");
        if(++downloads==1)throw new java.io.IOException("Interrupted download");
        percent.accept(42);
        if(!finishDownload.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError();
        status=FeatureStatus.AVAILABLE;
    }
    @Override public String select(String text)throws InterruptedException{
        selections++;prompt=text;
        if(delay)Thread.sleep(10000);
        return answer;
    }
    @Override public void close(){}
    private static TextView find(View v,String start){
        if(!v.isShown())return null;
        if(v instanceof TextView t&&(start==null?t instanceof EditText:t.getText().toString().startsWith(start)))return t;
        if(v instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            var t=find(group.getChildAt(i),start);
            if(t!=null)return t;
        }
        return null;
    }
    private static TextView inSheet(String start){
        for(View root:WindowInspector.getGlobalWindowViews()){
            if(find(root,"Available reports")!=null||find(root,"Browse all reports")!=null)return find(root,start);
        }
        return null;
    }
    private static View control(View v,String label){
        if(!v.isShown())return null;
        if(label.equals(v.getContentDescription()))return v;
        if(v instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View item=control(group.getChildAt(i),label);
            if(item!=null)return item;
        }
        return null;
    }
    private static View control(String label){return control(inSheet(null).getRootView(),label);}
    private void ask(String text){
        test.runOnMainSync(()->{
            inSheet(null).setText(text);
            control("Send question").performClick();
        });
    }
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<100;i++){
            var task=new FutureTask<Boolean>(condition::getAsBoolean);
            test.runOnMainSync(task);
            if(task.get())return;
            Thread.sleep(40);
        }
        throw new AssertionError();
    }
    private void loopChecks()throws Exception{
        var progress=new java.util.ArrayList<Integer>();
        var base=new org.json.JSONObject().put("text","Answer").put("details","Source").put("basis","sample");
        var explained=AskLoop.explain(base,p->"model text",(reply,state)->{
            if(state.isEmpty())return new org.json.JSONObject().put("prompt","facts")
                .put("state",new org.json.JSONObject().put("review","explain"));
            return new org.json.JSONObject().put("explanation","Checked fact").put("proof","Verified");
        },progress::add);
        if(!explained.getString("text").equals("Answer\n\nChecked fact")||explained.has("basis")||
            !explained.getString("details").endsWith("Verified")||!progress.equals(java.util.List.of(AskLoop.EXPLAINING)))
            throw new AssertionError("Missing verified explanation");
        progress.clear();
        var attempts=new java.util.ArrayDeque<>(java.util.List.of("explain","revise","check"));
        var recovered=AskLoop.explain(new org.json.JSONObject().put("text","Original"),
            p->p.equals("explain")?"":p.equals("revise")?"Corrected":"YES",(raw,state)->{
                if(attempts.isEmpty()){
                    if(!raw.equals("YES"))throw new AssertionError("Skipped final verification");
                    return new org.json.JSONObject().put("explanation","Corrected").put("proof","Rechecked");
                }
                String stage=attempts.remove();
                return new org.json.JSONObject().put("prompt",stage)
                    .put("state",new org.json.JSONObject().put("review",stage));
            },progress::add);
        if(!recovered.getString("text").equals("Original\n\nCorrected")||
            !progress.equals(java.util.List.of(AskLoop.EXPLAINING,AskLoop.REPHRASING,AskLoop.VERIFYING)))
            throw new AssertionError("Explanation did not recover");
        try{
            var stopped=AskLoop.explain(new org.json.JSONObject().put("text","Original"),
                p->{Thread.currentThread().interrupt();return "Late";},(raw,state)->{
                    if(!state.isEmpty())throw new AssertionError("Cancelled retry reached the verifier");
                    return new org.json.JSONObject().put("prompt","retry")
                        .put("state",new org.json.JSONObject().put("review","revise"));
                },progress::add);
            if(stopped!=null)throw new AssertionError("Cancelled retry was displayed");
        }finally{Thread.interrupted();}
        var fallback=new org.json.JSONObject().put("text","Original");
        if(AskLoop.explain(fallback,p->{throw new java.io.IOException();},(r,state)->
            new org.json.JSONObject().put("prompt","facts").put("state",new org.json.JSONObject().put("review","reason")),
            progress::add)!=fallback||!fallback.getString("text").equals("Original"))throw new AssertionError();
        progress.clear();
        var result=AskLoop.run("question",prompt->prompt.equals("question")?"LOOKUP":"done",(reply,state)->{
            if(reply.equals("LOOKUP")){
                return new org.json.JSONObject().put("prompt","evidence")
                    .put("state",new org.json.JSONObject().put("results",new org.json.JSONArray().put("sample")));
            }
            if(!state.contains("sample"))throw new AssertionError();
            return new org.json.JSONObject().put("text",reply);
        },progress::add);
        if(!"done".equals(result.getString("text"))||!progress.equals(java.util.List.of(1)))throw new AssertionError();
        progress.clear();
        var retried=AskLoop.run("initial",prompt->prompt,(reply,state)->{
            if(reply.equals("verified"))return new org.json.JSONObject().put("text",reply);
            var next=new org.json.JSONObject().put("review","answer");
            if(reply.equals("initial"))next.put("retry_reason","relevance");
            return new org.json.JSONObject().put("state",next)
                .put("prompt",reply.equals("initial")?"retry":"verified");
        },progress::add);
        if(!retried.getString("text").equals("verified")||
            !progress.equals(java.util.List.of(AskLoop.REPHRASING,AskLoop.VERIFYING)))throw new AssertionError();
        try{
            var stopped=AskLoop.run("question",prompt->{Thread.currentThread().interrupt();return "late";},
                (reply,state)->{throw new AssertionError("Cancelled tool dispatched");},progress::add);
            if(stopped!=null)throw new AssertionError();
        }finally{Thread.interrupted();}
    }
    private AskMemory.Turn saved(AskMemory memory)throws Exception{
        var future=new java.util.concurrent.CompletableFuture<AskMemory.Turn>();
        memory.load(future::complete);
        return future.get(5,java.util.concurrent.TimeUnit.SECONDS);
    }
    private void memoryChecks()throws Exception{
        var c=test.getTargetContext();
        var memory=new AskMemory(c);
        memory.enable(true);
        var rows=new org.json.JSONArray().put(new org.json.JSONObject().put("analysis",
            new org.json.JSONObject().put("selection",new org.json.JSONArray().put("generated-row"))));
        var answer=new LocalReport.Answer("Generated reply","Generated tip","Generated sources");
        var turn=new AskMemory.Turn(1234,"Generated question","Generated title",answer,"Generated context",rows);
        memory.save(turn);
        var copy=saved(new AskMemory(c));
        if(copy==null||!copy.answer().equals(answer)||!copy.question().equals(turn.question())||
            !copy.evidence().toString().equals(rows.toString())||!copy.context().equals(turn.context()))
            throw new AssertionError("Incomplete saved context");
        var file=new java.io.File(c.getNoBackupFilesDir(),"ask-turn.bin");
        String bytes=new String(java.nio.file.Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.ISO_8859_1);
        if(bytes.contains("Generated")||bytes.contains("generated-row"))throw new AssertionError("Unprotected chat");
        memory.save(turn);
        memory.enable(false);
        memory.save(turn);
        memory.enable(true);
        if(saved(memory)!=null||file.exists())throw new AssertionError("Forgotten context restored");
    }
    void run()throws Exception{
        memoryChecks();
        loopChecks();
        var c=test.getTargetContext();
        var prefs=c.getSharedPreferences("controls",0);
        prefs.edit().putBoolean("nano",false).remove("nanoSetupDismissed").commit();
        var a=test.startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.runOnMainSync(()->{
                var ui=new NightUi(a);
                var body=ui.stack(false);
                finder=new ReportFinder(ui,body,()->this,()->wifi,speech);
                today=(NightUi.Row)((LinearLayout)body.getChildAt(0)).getChildAt(0);
                setting=ui.row(ui.group(body,0),R.drawable.ic_phone,NightUi.ACCENT,"Test","",null);
                finder.settings(setting);
                finder.setupButton(body);
                setup=(TextView)body.getChildAt(body.getChildCount()-1);
                finder.check();
            });
            until(()->setting.detail.getText().toString().startsWith("Off")&&calls==0);
            test.runOnMainSync(()->finder.enable(true));
            until(()->setting.detail.getText().toString().contains("needs a download"));
            until(()->today.name.getText().equals("Set up Ask BodyReadout")&&downloads==0);
            test.runOnMainSync(()->today.performClick());
            until(()->inSheet("Download Gemini Nano")!=null&&inSheet("Not now")!=null&&inSheet(null)==null);
            test.runOnMainSync(()->inSheet("Not now").performClick());
            until(()->inSheet("Download Gemini Nano")==null&&inSheet("Latest weight")!=null);
            test.runOnMainSync(finder::pause);
            test.runOnMainSync(finder::check);
            until(()->setup.getText().equals("Download Gemini Nano")&&today.name.getText().equals("Find a report")
                &&prefs.getBoolean("nanoSetupDismissed",false)&&downloads==0);
            prefs.edit().remove("nanoSetupDismissed").commit();
            status=FeatureStatus.UNAVAILABLE;
            test.runOnMainSync(finder::check);
            until(()->setting.detail.getText().toString().contains("unavailable")
                &&setup.getVisibility()==View.GONE&&today.name.getText().equals("Find a report"));
            status=FeatureStatus.DOWNLOADING;
            test.runOnMainSync(finder::check);
            until(()->setting.detail.getText().toString().contains("downloading"));
            status=FeatureStatus.DOWNLOADABLE;
            test.runOnMainSync(finder::check);
            until(()->today.name.getText().equals("Set up Ask BodyReadout"));
            test.runOnMainSync(()->today.performClick());
            until(()->inSheet("Download Gemini Nano")!=null);
            test.runOnMainSync(()->inSheet("Download Gemini Nano").performClick());
            until(()->inSheet("Connect to unmetered Wi-Fi")!=null&&downloads==0);
            wifi=true;
            test.runOnMainSync(()->inSheet("Download Gemini Nano").performClick());
            until(()->inSheet("Check again")!=null&&downloads==1);
            test.runOnMainSync(()->inSheet("Check again").performClick());
            until(()->inSheet("Download Gemini Nano")!=null&&downloads==1);
            test.runOnMainSync(()->inSheet("Download Gemini Nano").performClick());
            until(()->inSheet("Downloading Gemini Nano · 42%")!=null&&inSheet("Download Gemini Nano")==null);
            finishDownload.countDown();
            until(()->inSheet(null)!=null&&today.name.getText().equals("Ask BodyReadout")&&downloads==2);
            until(()->!control("Send question").isEnabled()&&inSheet("What would you")!=null);
            if(c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED){
                test.runOnMainSync(()->{
                    inSheet(null).setText("Compare");
                    control("Dictate question").performClick();
                });
                until(()->control("Stop dictation")!=null&&!control("Send question").isEnabled());
                test.runOnMainSync(()->{
                    speech.out.words("my");
                    speech.out.words("my workouts");
                    control("Stop dictation").performClick();
                    speech.out.words("Late callback");
                });
                until(()->speech.closed&&inSheet(null).getText().toString().equals("Compare my workouts")
                    &&control("Send question").isEnabled()&&selections==0);
                test.runOnMainSync(()->{
                    inSheet(null).setText("");
                    speech.available=false;
                    control("Dictate question").performClick();
                });
                until(()->inSheet("On-device dictation is unavailable")!=null&&inSheet(null).isEnabled());
                speech.available=true;
            }
            int generated=90+7;
            Latest.note(c,"glucose",System.currentTimeMillis(),Integer.toString(generated));
            test.runOnMainSync(()->inSheet("What was my last blood sugar?").performClick());
            until(()->inSheet("Your latest blood sugar reading was "+generated)!=null&&selections==0);
            test.runOnMainSync(()->inSheet("Latest blood sugar").performClick());
            until(()->inSheet("Today → Latest readings · "+generated)!=null);
            test.runOnMainSync(()->{
                control("Copy response").performClick();
                var clip=c.getSystemService(android.content.ClipboardManager.class).getPrimaryClip();
                String expected=inSheet("Your latest blood sugar").getText()+"\n\n"+inSheet("Check the timing").getText();
                if(clip==null||!expected.contentEquals(clip.getItemAt(0).getText())
                    ||!clip.getDescription().getExtras().getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE))
                    throw new AssertionError("Copy should contain just the sensitive answer and tip");
            });
            test.runOnMainSync(()->{
                inSheet(null).setText("Unsent draft");
                control("Close").performClick();
            });
            test.runOnMainSync(()->today.performLongClick());
            until(()->inSheet("Temporary chat")!=null&&inSheet("What would you")!=null&&inSheet("Resumed from")==null);
            test.runOnMainSync(()->inSheet("What was my last blood sugar?").performClick());
            until(()->inSheet("Your latest blood sugar")!=null);
            test.runOnMainSync(()->control("New chat").performClick());
            test.runOnMainSync(()->control("Close").performClick());
            test.runOnMainSync(()->today.performClick());
            until(()->inSheet("Resumed from")!=null&&inSheet("Your latest blood sugar reading was "+generated)!=null
                &&inSheet(null).length()==0&&control("Copy response")!=null&&selections==0);
            test.runOnMainSync(()->inSheet("Latest blood sugar").performClick());
            until(()->inSheet("Today → Latest readings · "+generated)!=null);
            answer=" PRESSURE\n";
            ask("What about blood pressure?");
            until(()->inSheet("Latest blood pressure")!=null&&inSheet("Your latest blood sugar")!=null);
            if(!prompt.contains("Previous topic: GLUCOSE")||!prompt.contains("What about blood pressure?")
                ||prompt.contains("WORKOUTS")||prompt.contains(generated+" mg/dL"))throw new AssertionError();
            for(String invalid:new String[]{"WORKOUTS","GLUCOSE and more","NONE"}){
                answer=invalid;
                test.runOnMainSync(()->control("New chat").performClick());
                until(()->inSheet("What would you")!=null&&inSheet("Your latest blood sugar")==null);
                if(saved(finder.memory)!=null)throw new AssertionError("New chat retained the old answer");
                ask("Unmatched question");
                until(()->inSheet("I couldn’t match")!=null);
                if(prompt.contains("Previous topic:"))throw new AssertionError();
                test.runOnMainSync(()->inSheet("Edit question").performClick());
                until(()->inSheet(null).getText().toString().equals("Unmatched question"));
            }
            delay=true;
            ask("A slow question");
            until(()->selections==5&&control("Stop response")!=null);
            test.runOnMainSync(()->{
                inSheet(null).setText("Next question");
                control("Stop response").performClick();
            });
            until(()->inSheet("Stopped.")!=null&&inSheet(null).getText().toString().equals("Next question"));
            delay=false;
            status=FeatureStatus.UNAVAILABLE;
            test.runOnMainSync(()->control("Send question").performClick());
            until(()->inSheet("Gemini Nano couldn’t respond")!=null);
            if(selections!=5)throw new AssertionError();
            test.runOnMainSync(()->inSheet("Browse all reports").performClick());
            until(()->inSheet("Available reports")!=null&&inSheet("Workouts")==null);
            test.runOnMainSync(finder::pause);
            test.runOnMainSync(()->finder.enable(false));
            test.runOnMainSync(()->today.performClick());
            until(()->inSheet("Off")!=null&&inSheet(null)==null);
            test.runOnMainSync(()->((View)inSheet("Latest blood pressure").getParent().getParent()).performClick());
            until(()->inSheet("I don’t see a blood pressure")!=null&&inSheet("Stopped.")==null);
        }finally{
            finishDownload.countDown();
            test.runOnMainSync(()->{if(finder!=null)finder.pause();a.finish();});
            new AskMemory(c).clear();
            prefs.edit().remove("nano").remove("rememberAsk").remove("nanoSetupDismissed").commit();
        }
    }
}
