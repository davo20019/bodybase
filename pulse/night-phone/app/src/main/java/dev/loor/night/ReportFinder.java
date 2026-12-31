package dev.loor.night;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.PersistableBundle;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import com.google.mlkit.genai.common.FeatureStatus;
import java.util.concurrent.*;
import java.util.function.*;
import static dev.loor.night.NightUi.*;

/** Tool calls and their results stay on this phone. Only completed answers can become resumable. */
final class ReportFinder {
    interface Model extends AutoCloseable {
        int status()throws Exception;
        void download(IntConsumer percent)throws Exception;
        String select(String prompt)throws Exception;
        @Override void close();
    }
    // An Android model download must never block opening an ordinary report.
    private static final ExecutorService worker=Executors.newFixedThreadPool(2);
    private final NightUi ui;
    private final NightUi.Row today;
    private final Supplier<Model> client;
    private final AskVoice.Input voiceInput;
    final AskMemory memory;
    private final Request availability=new Request();
    private NightUi.Row setting;
    private TextView setup;
    private enum State { OFF, CHECKING, UNAVAILABLE, OFFER, DOWNLOADING, RETRY, READY }
    private State state=State.CHECKING;
    private final BooleanSupplier wifi;
    private static final String DISMISSED="nanoSetupDismissed";
    private final Runnable recheck=this::check;
    private Sheet sheet;
    private String status;

    ReportFinder(NightUi ui,LinearLayout body,Supplier<Model> client){
        this(ui,body,client,()->hasWifi(ui));
    }
    ReportFinder(NightUi ui,LinearLayout body,Supplier<Model> client,BooleanSupplier wifi){
        this(ui,body,client,wifi,AskVoice.onDevice(ui.a));
    }
    ReportFinder(NightUi ui,LinearLayout body,Supplier<Model> client,BooleanSupplier wifi,AskVoice.Input voiceInput){
        memory=new AskMemory(ui.a);
        this.voiceInput=voiceInput;
        this.wifi=wifi;
        this.ui=ui;
        this.client=client;
        today=ui.row(ui.group(body,14),R.drawable.ic_ask,ACCENT,"Find a report","",v->{
            if(sheet!=null)return;
            sheet=new Sheet(false);
            sheet.show();
        });
        today.setOnLongClickListener(v->{
            if(state!=State.READY||sheet!=null)return false;
            sheet=new Sheet(true);
            sheet.show();
            return true;
        });
    }
    boolean enabled(){return ui.a.getSharedPreferences("controls",0).getBoolean("nano",true);}
    void settings(NightUi.Row row){setting=row;}
    void setupButton(LinearLayout parent){
        setup=ui.button("",false);
        setup.setVisibility(View.GONE);
        setup.setOnClickListener(v->{
            if(state==State.OFFER)download();
            else check();
        });
        parent.addView(setup,ui.full(8));
    }
    void enable(boolean on){
        ui.a.getSharedPreferences("controls",0).edit().putBoolean("nano",on).apply();
        check();
    }
    void pause(){
        setting.removeCallbacks(recheck);
        availability.cancel();
        if(sheet!=null&&!sheet.voice.requesting())sheet.dismiss();
    }
    void stop(){if(sheet!=null)sheet.dismiss();}
    void voicePermission(boolean granted){
        if(sheet!=null)sheet.voice.permission(granted);
    }

    // Closing the sheet, changing the setting or choosing another report invalidates late callbacks.
    private interface Job<T>{T call(IntConsumer progress)throws Exception;}
    private final class Request {
        private Future<?> pending;
        private int generation;
        void cancel(){
            generation++;
            if(pending!=null)pending.cancel(true);
            pending=null;
        }
        <T> void run(Callable<T> work,Consumer<T> done){
            run(unused->work.call(),ignored->{},done);
        }
        <T> void run(Job<T> work,IntConsumer progress,Consumer<T> done){
            cancel();
            int id=generation;
            pending=worker.submit(()->{
                T value;
                try{value=work.call(percent->ui.a.getMainExecutor().execute(()->{
                    if(id==generation&&pending!=null)progress.accept(percent);
                }));}
                catch(Exception|LinkageError unavailable){value=null;}
                T result=value;
                ui.a.getMainExecutor().execute(()->{
                    if(id!=generation||ui.a.isFinishing()||ui.a.isDestroyed())return;
                    pending=null;
                    done.accept(result);
                });
            });
        }
    }
    private boolean offer(){
        return state==State.OFFER&&!ui.a.getSharedPreferences("controls",0).getBoolean(DISMISSED,false);
    }
    private void display(State next,String text){
        state=next;
        status=text;
        setting.subtitle(text);
        if(next==State.READY){
            ui.set(today.name,"Ask BodyReadout");
            today.subtitle("");
        }else if(offer()){
            ui.set(today.name,"Set up Ask BodyReadout");
            today.subtitle("Runs on this phone");
        }else{
            ui.set(today.name,"Find a report");
            today.subtitle(next==State.DOWNLOADING||next==State.RETRY?text:"");
        }
        action(switch(next){
            case OFFER -> "Download Gemini Nano";
            case RETRY -> "Check again";
            default -> "";
        });
        if(sheet!=null)sheet.refresh();
    }
    private void action(String label){
        setup.setText(label);
        setup.setVisibility(label.isEmpty()?View.GONE:View.VISIBLE);
    }
    private static boolean hasWifi(NightUi ui){
        var manager=ui.a.getSystemService(ConnectivityManager.class);
        var network=manager.getNetworkCapabilities(manager.getActiveNetwork());
        return network!=null&&network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            &&network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            &&network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }
    private void download(){
        if(!enabled()||state!=State.OFFER)return;
        if(!wifi.getAsBoolean()){
            display(State.OFFER,"Connect to unmetered Wi-Fi with internet access, then tap Download Gemini Nano again.");
            return;
        }
        display(State.DOWNLOADING,"Requesting Gemini Nano from Android…");
        availability.run(progress->{
            try(var nano=client.get()){
                if(nano.status()==FeatureStatus.DOWNLOADABLE&&wifi.getAsBoolean()&&!Thread.currentThread().isInterrupted()){
                    nano.download(progress);
                }
                return nano.status();
            }
        },percent->display(State.DOWNLOADING,"Downloading Gemini Nano · "+percent+"%"),value->{
            if(value==null||value==FeatureStatus.DOWNLOADABLE){
                display(State.RETRY,"Android couldn’t finish the download. Check Wi-Fi and free space, then check again.");
            }else updateStatus(value);
        });
    }
    private String prompt(String question,String context){
        if(!PhoneHost.LOCAL)return LocalReport.prompt(question,false,context);
        return PhoneHost.call(ui.a,"ask_instructions")+(context==null?"":"Previous plan: "+context+"\n")
            +"Question: "+question+"\nPlan:";
    }
    void check(){
        if(sheet!=null&&state==State.READY&&enabled())return;
        setting.removeCallbacks(recheck);
        availability.cancel();
        if(!enabled()){display(State.OFF,"Off · Choose reports manually");return;}
        if(state!=State.DOWNLOADING)display(State.CHECKING,"Checking for Gemini Nano…");
        availability.run(()->{try(var nano=client.get()){return nano.status();}},this::updateStatus);
    }
    private void updateStatus(Integer value){
        if(value==null){display(State.RETRY,"Couldn’t check Gemini Nano. Try again later.");return;}
        switch(value){
            case FeatureStatus.AVAILABLE -> display(State.READY,"Ready");
            case FeatureStatus.DOWNLOADABLE -> display(State.OFFER,"Gemini Nano needs a download. It may use several GB. Start on unmetered Wi-Fi.");
            case FeatureStatus.DOWNLOADING -> {
                display(State.DOWNLOADING,"Android is downloading Gemini Nano…");
                setting.postDelayed(recheck,15000);
            }
            default -> display(State.UNAVAILABLE,"Gemini Nano is unavailable on this phone.");
        }
    }

    /** Drafts and unfinished turns belong only to this window. */
    private final class Sheet extends Dialog {
        private final Request request=new Request();
        private final ScrollView scroll=new ScrollView(ui.a);
        private final LinearLayout body=ui.stack(false),welcome=ui.stack(false),setupPanel=ui.stack(false),
            thread=ui.stack(false),reports=ui.stack(false),composer=ui.stack(true);
        private final EditText question=new EditText(ui.a);
        private final TextView title,detail,intro,browse,install=ui.button("Download Gemini Nano",true),later=ui.button("Not now",false);
        private final ImageView send,reset,mic;
        private final AskVoice voice;
        private TextView pending;
        private View followUp;
        private String previous,activeQuestion,lastTurn;
        private org.json.JSONArray evidence;
        private boolean browsing,opened,loading;
        private final boolean temporary;
        Sheet(boolean temporary){
            super(ui.a,R.style.NightTheme);
            this.temporary=temporary;
            requestWindowFeature(Window.FEATURE_NO_TITLE);
            var window=getWindow();
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            var root=ui.stack(false);
            ui.insets(window,root);
            var header=ui.stack(true);
            header.setPadding(ui.dp(18),ui.dp(6),ui.dp(6),ui.dp(6));
            var config=ui.a.getResources().getConfiguration();
            boolean compact=config.screenWidthDp<350*config.fontScale;
            if(!compact){
                var brand=ui.image(R.drawable.logo,INK,32);
                brand.clearColorFilter();
                header.addView(brand);
            }
            title=ui.text("",compact?BODY:SECTION,INK,true);
            title.setAccessibilityHeading(true);
            if(!compact)ui.pad(title,10,0);
            header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            reset=control(R.drawable.ic_new_chat,"New chat",v->clearChat());
            header.addView(reset);
            header.addView(control(R.drawable.ic_close,"Close",v->dismiss()));
            root.addView(header,ui.full(0));
            ui.hairline(root);
            scroll.setVerticalScrollBarEnabled(false);
            ui.pad(body,20,12);
            scroll.addView(body);
            root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            body.addView(setupPanel,ui.full(0));
            intro=ui.note(setupPanel,"Gemini Nano can read selected tool results on this phone to answer your questions. "
                +"Google collects usage and performance metrics.",0);
            detail=ui.note(setupPanel,"",8);
            detail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            install.setOnClickListener(v->{if(state==State.RETRY)check();else download();});
            setupPanel.addView(install,ui.full(14));
            later.setOnClickListener(v->{
                ui.a.getSharedPreferences("controls",0).edit().putBoolean(DISMISSED,true).apply();
                display(State.OFFER,status);
            });
            setupPanel.addView(later,ui.full(8));

            body.addView(welcome,ui.full(0));
            var privacy=ui.text(temporary?"On this phone · Won’t change your saved chat":memory.enabled()?"Last exchange saved on this phone · New chat clears it"
                :"On-device AI · Chat clears when you close it",14,SOFT,false);
            privacy.setCompoundDrawables(ui.icon(R.drawable.ic_shield,SOFT,17),null,null,null);
            privacy.setCompoundDrawablePadding(ui.dp(6));
            welcome.addView(privacy,ui.full(0));
            var ask=ui.text("What would you like to know?",24,INK,true);
            ask.setLetterSpacing(-.02f);ask.setAccessibilityHeading(true);
            welcome.addView(ask,ui.full(10));
            ui.note(welcome,"Not medical advice.",6);
            if(PhoneHost.LOCAL){
                welcome.addView(toolSuggestion("What stands out in my last 14 days?",R.drawable.ic_dashboard,"SUMMARY 14 OVERVIEW"),ui.full(14));
                welcome.addView(toolSuggestion("How do my last 7 days of workouts and sleep compare?",R.drawable.ic_workout,"COMPARE 7 WORKOUT SLEEP"),ui.full(8));
                welcome.addView(toolSuggestion("Do I sleep longer with less screen time before bed?",R.drawable.ic_moon,"RELATE 30 BEDTIME SLEEP"),ui.full(8));
                welcome.addView(suggestion(LocalReport.CUFF),ui.full(8));
            }else{
                for(var r:new LocalReport[]{LocalReport.CHECK_IN,LocalReport.GLUCOSE,LocalReport.PRESSURE,LocalReport.WEIGHT})
                    welcome.addView(suggestion(r),ui.full(r==LocalReport.CHECK_IN?14:8));
            }
            body.addView(thread,ui.full(0));
            browse=link("Browse all reports",R.drawable.ic_list,v->{
                browsing=!browsing;
                refresh();
                hideKeyboard();
                if(browsing)reveal(v);
            });
            body.addView(browse,ui.full(6));
            body.addView(reports,ui.full(0));
            ui.heading(reports,"Available reports",false);
            var list=ui.group(reports,10);
            for(var report:LocalReport.values())if(report.supported(PhoneHost.LOCAL))
                ui.row(list,report.icon,ACCENT,report.title,"",v->start(report.question,report));
            var voiceStatus=ui.text("",SMALL,SOFT,false);
            ui.pad(voiceStatus,20,4);
            root.addView(voiceStatus,ui.full(0));
            compose(root);
            mic=control(R.drawable.ic_mic,"Dictate question",v->dictate());
            mic.setColorFilter(ACCENT);
            composer.addView(mic);
            voice=new AskVoice(ui,voiceInput,question,voiceStatus,mic,this::updateSend);
            send=control(R.drawable.ic_send,"Send question",v->{
                if(pending!=null){
                    request.cancel();
                    finishReply("Stopped. You can ask again or choose a report.");
                    return;
                }
                String text=question.getText().toString().trim();
                if(text.isEmpty()||state!=State.READY||!enabled())return;
                question.setText("");
                start(text,null);
            });
            composer.addView(send);
            setContentView(root);
            refresh();
        }
        private void dictate(){
            if(state!=State.READY||!enabled())return;
            hideKeyboard();
            voice.tap();
        }
        private ImageView control(int icon,String label,View.OnClickListener click){
            var button=ui.image(icon,INK,48);
            ui.pad(button,12,12);
            ui.ripple(button,0,24);
            button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            button.setContentDescription(label);
            ui.asButton(button);
            button.setOnClickListener(click);
            return button;
        }
        private TextView link(String label,int icon,View.OnClickListener click){
            var t=ui.text(label,SMALL+1,ACCENT,true);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setMinHeight(ui.dp(48));
            t.setCompoundDrawables(ui.icon(icon,ACCENT,20),null,null,null);
            t.setCompoundDrawablePadding(ui.dp(8));
            ui.ripple(t,0,12);
            ui.asButton(t);
            t.setOnClickListener(click);
            return t;
        }
        private TextView suggestion(LocalReport report){
            return suggestion(report.question,report.icon,v->start(report.question,report));
        }
        private TextView toolSuggestion(String text,int icon,String plan){
            return suggestion(text,icon,v->start(text,null,plan));
        }
        private TextView suggestion(String text,int icon,View.OnClickListener click){
            var t=link(text,icon,click);
            t.setTextColor(INK);
            t.setCompoundDrawables(ui.icon(icon,ACCENT,22),null,ui.icon(R.drawable.ic_chevron,SOFT,18),null);
            t.setCompoundDrawablePadding(ui.dp(12));
            ui.rippleCard(t,CARD,16,LINE,Math.max(1,ui.dp(1)),ACCENT);
            ui.pad(t,14,12);
            return t;
        }
        private void compose(LinearLayout root){
            composer.setBackground(ui.round(CARD,28));
            ui.outline(composer,28);
            ui.pad(composer,5,5);
            var lp=ui.full(6);
            lp.leftMargin=lp.rightMargin=ui.dp(14);
            lp.bottomMargin=ui.dp(12);
            root.addView(composer,lp);
            question.setHint("Ask about your data");
            question.setHintTextColor(SOFT);
            question.setTextColor(INK);
            question.setTextSize(BODY);
            question.setBackground(null);
            ui.pad(question,12,8);
            question.setMinHeight(ui.dp(48));
            question.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            question.setTypeface(ui.face(false));
            question.setHorizontallyScrolling(false);
            question.setMaxLines(3);
            question.setSaveEnabled(false);
            question.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            question.setImeOptions(EditorInfo.IME_ACTION_SEND|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            question.setOnEditorActionListener((v,id,event)->{
                if(id!=EditorInfo.IME_ACTION_SEND)return false;
                if(pending==null&&send.isEnabled())send.performClick();
                return true;
            });
            question.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){}
                public void afterTextChanged(Editable s){updateSend();}
            });
            composer.addView(question,new LinearLayout.LayoutParams(0,-2,1));
        }
        private void updateSend(){
            boolean busy=pending!=null;
            mic.setVisibility(busy?View.GONE:View.VISIBLE);
            send.setEnabled(busy||(!voice.active()&&!question.getText().toString().trim().isEmpty()));
            send.setContentDescription(busy?"Stop response":"Send question");
            send.setImageResource(busy?R.drawable.ic_stop:R.drawable.ic_send);
            send.setColorFilter(send.isEnabled()?ON_ACCENT:SOFT);
            ui.ripple(send,send.isEnabled()?ACCENT:TINT,24);
        }
        private void restore(AskMemory.Turn turn){
            if(sheet!=this||!isShowing())return;
            loading=false;
            if(turn!=null&&state==State.READY&&memory.enabled()){
                previous=turn.context();
                evidence=turn.evidence();
                String time=android.text.format.DateUtils.formatDateTime(ui.a,turn.time(),
                    android.text.format.DateUtils.FORMAT_SHOW_DATE|android.text.format.DateUtils.FORMAT_SHOW_TIME|
                    android.text.format.DateUtils.FORMAT_ABBREV_MONTH);
                ui.note(thread,"Resumed from "+time+" · New chat clears saved context",0);
                activeQuestion=turn.question();
                bubble(activeQuestion);
                renderAnswer(turn.title(),turn.answer());
                scroll.post(()->scroll.scrollTo(0,0));
            }
            refresh();
        }
        void refresh(){
            if(!opened&&state==State.READY&&thread.getChildCount()==0){
                opened=true;
                if(!temporary&&memory.enabled()){
                    loading=true;
                    memory.load(this::restore);
                }
            }
            boolean ready=state==State.READY,empty=thread.getChildCount()==0,showOffer=offer();
            title.setText(temporary?"Temporary chat":today.name.getText());
            reset.setVisibility(empty?View.GONE:View.VISIBLE);
            setupPanel.setVisibility(ready?View.GONE:View.VISIBLE);
            intro.setVisibility(showOffer?View.VISIBLE:View.GONE);
            detail.setText(state==State.OFFER&&!showOffer?"Set up Gemini Nano later in Settings → AI assistants.":status);
            install.setText(state==State.RETRY?"Check again":"Download Gemini Nano");
            install.setVisibility(showOffer||state==State.RETRY?View.VISIBLE:View.GONE);
            later.setVisibility(showOffer?View.VISIBLE:View.GONE);
            welcome.setVisibility(ready&&empty&&!loading&&!browsing?View.VISIBLE:View.GONE);
            composer.setVisibility(ready&&!loading?View.VISIBLE:View.GONE);
            browse.setVisibility(!loading&&(ready||!empty)?View.VISIBLE:View.GONE);
            browse.setText(!browsing?"Browse all reports":empty?"Back to questions":"Hide reports");
            reports.setVisibility(!loading&&(browsing||(!ready&&empty))?View.VISIBLE:View.GONE);
            question.setHint(empty?"Ask about your data":"Ask a follow-up");
            updateSend();
        }
        @Override protected void onStop(){
            request.cancel();
            voice.cancel();
            evidence=null;
            sheet=null;
            super.onStop();
        }
        private void clearChat(){
            if(!temporary)memory.clear();
            request.cancel();
            voice.cancel();
            previous=null;
            evidence=null;
            activeQuestion=lastTurn=null;
            pending=null;
            followUp=null;
            browsing=false;
            thread.removeAllViews();
            question.setText("");
            refresh();
            scroll.scrollTo(0,0);
        }
        private void hideKeyboard(){
            getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            question.clearFocus();
        }
        private void reveal(View view){
            scroll.post(()->{
                if(!view.isAttachedToWindow())return;
                var rect=new android.graphics.Rect();
                view.getDrawingRect(rect);
                scroll.offsetDescendantRectToMyCoords(view,rect);
                scroll.scrollTo(0,rect.top-ui.dp(12));
            });
        }
        private TextView bubble(String text){
            var bubble=ui.text(text,BODY,INK,false);
            bubble.setBackground(ui.round(TINT,18,LINE,Math.max(1,ui.dp(1))));
            ui.pad(bubble,16,12);
            var lp=ui.size(-2,-2);
            lp.gravity=Gravity.END;
            lp.leftMargin=ui.dp(38);
            lp.topMargin=thread.getChildCount()==0?0:ui.dp(22);
            thread.addView(bubble,lp);
            var name=ui.text("BodyReadout",SMALL,SOFT,true);
            name.setCompoundDrawables(ui.icon(R.drawable.ic_ask,SOFT,20),null,null,null);
            name.setCompoundDrawablePadding(ui.dp(7));
            thread.addView(name,ui.full(18));
            pending=ui.text("Choosing what to check…",BODY,SOFT,false);
            pending.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            thread.addView(pending,ui.full(8));
            return bubble;
        }
        private void start(String text,LocalReport direct){start(text,direct,null);}
        private void start(String text,LocalReport direct,String plan){
            voice.cancel();
            if(pending!=null){
                request.cancel();
                finishReply("Stopped.");
            }
            hideKeyboard();
            browsing=false;
            if(followUp!=null){thread.removeView(followUp);followUp=null;}
            // Keep the last completed turn intact until a replacement succeeds.
            var prior=evidence;
            activeQuestion=text;
            var bubble=bubble(text);
            refresh();
            reveal(bubble);
            if(direct!=null){read(direct);return;}
            if(plan!=null){runTools(plan,text);return;}
            boolean local=PhoneHost.LOCAL;
            String context=previous;
            String conversation=lastTurn;
            String unit=Latest.pounds(ui.a)?"lb":"kg";
            request.run(progress->{
                try(var nano=client.get()){
                    if(nano.status()!=FeatureStatus.AVAILABLE||Thread.currentThread().isInterrupted())return null;
                    String prompt=local?PhoneHost.call(ui.a,"ask_route",text):prompt(text,context);
                    var result=AskLoop.run(prompt,nano::select,(raw,agent)->local?
                        new org.json.JSONObject(PhoneHost.call(ui.a,"ask_step",text,
                            context==null?"":context,raw,agent.equals("{}")?
                                new org.json.JSONObject().put("review","route").put("prior",prior)
                                    .put("conversation",conversation).toString():agent,unit)):
                        new org.json.JSONObject().put("plan",raw),progress);
                    if(result!=null&&local&&result.has("eligible"))
                        return explain(text,unit,result,nano,progress);
                    return result;
                }
            },count->pending.setText(count==AskLoop.EXPLAINING?"Interpreting the results…":
                count==AskLoop.REPHRASING?"Rephrasing and checking again…":
                count==AskLoop.VERIFYING?"Checking what’s needed to answer…":count==0?"Looking for another way to answer…":
                "Checked "+count+(count==1?" source":" sources")+" · Working on your answer…"),step->{
                if(step==null){unmatched(text,true);return;}
                if(step.has("text")){
                    String topic=step.optString("context");
                    if(!topic.isBlank())previous=topic;
                    showAnswer(step.optString("title"),new LocalReport.Answer(step.optString("text"),
                        "",step.optString("details")),step.optJSONArray("memory"));
                    return;
                }
                String answer=step.optString("plan");
                var report=LocalReport.match(answer,local);
                if(report!=null)read(report);
                else if(local&&answer.trim().equals("TODAY"))read(LocalReport.CHECK_IN);
                else if(local&&!answer.isBlank()&&!answer.trim().equals("NONE"))runTools(answer,text);
                else unmatched(text,false);
            });
        }
        private void unmatched(String text,boolean unavailable){
            finishReply(unavailable?"Gemini Nano couldn’t respond. Try again or choose a report."
                :"I couldn’t match that question. Try naming a measure and a time period, or browse the available reports.");
            followUp=link("Edit question",R.drawable.ic_new_chat,v->{
                if(question.length()>0){question.setError("Send or clear your draft first");return;}
                question.setText(text);
                question.setSelection(text.length());
                question.requestFocus();
                getWindow().getInsetsController().show(WindowInsets.Type.ime());
            });
            thread.addView(followUp,ui.full(4));
        }
        private org.json.JSONObject explain(String text,String unit,org.json.JSONObject result,Model nano,IntConsumer progress){
            return AskLoop.explain(result,nano::select,(raw,state)->new org.json.JSONObject(
                PhoneHost.call(ui.a,"ask_explanation",text,state.isEmpty()?result.toString():"",unit,raw,state)),progress);
        }
        private void runTools(String plan,String text){
            pending.setText("Checking your local records…");
            String unit=Latest.pounds(ui.a)?"lb":"kg";
            request.run(progress->{
                String json=PhoneHost.call(ui.a,"ask_data",plan,unit,"explain");
                var result=json.isEmpty()?new org.json.JSONObject():new org.json.JSONObject(json);
                if(!result.has("basis")||Thread.currentThread().isInterrupted())return result;
                try(var nano=client.get()){
                    return explain(text,unit,result,nano,progress);
                }catch(Exception unavailable){
                    result.remove("basis");
                    return result;
                }
            },count->pending.setText(count==AskLoop.EXPLAINING?"Interpreting the results…":
                count==AskLoop.REPHRASING?"Rephrasing and checking again…":
                "Checking the explanation against your records…"),result->{
                if(result==null){finishReply("I couldn’t read those records. Try again later.");return;}
                if(result.length()==0){unmatched(text,false);return;}
                previous=result.optString("context");
                showAnswer(result.optString("title"),new LocalReport.Answer(result.optString("text"),
                    result.optString("tip"),result.optString("details")));
                if(previous.startsWith("SUMMARY ")&&!previous.endsWith(" OVERVIEW")){
                    String[] parts=previous.split(" ",3);
                    if(parts[1].matches("[1-9][0-9]*")){
                        followUp=toolSuggestion("Compare with the previous "+parts[1]+" days",R.drawable.ic_training,
                            "COMPARE "+parts[1]+" "+parts[2]);
                        thread.addView(followUp,ui.full(12));
                    }
                }
            });
        }
        private void finishReply(String text){finishReply(text,"");}
        private void finishReply(String text,String tip){
            pending.setTextColor(INK);
            pending.setText(text);
            if(!tip.isEmpty())thread.addView(ui.text(tip,BODY,INK,false),ui.full(10));
            String reply=tip.isEmpty()?text:text+"\n\n"+tip;
            var copy=link("Copy",R.drawable.ic_copy,v->copyReply((TextView)v,reply));
            copy.setContentDescription("Copy response");
            thread.addView(copy,ui.size(-2,-2));
            reveal(pending);
            pending=null;
            updateSend();
        }
        private void copyReply(TextView button,String reply){
            var clip=ClipData.newPlainText("BodyReadout",reply);
            var extras=new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
            clip.getDescription().setExtras(extras);
            try{
                ui.a.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            }catch(SecurityException denied){
                Toast.makeText(ui.a,"Couldn’t copy this response",Toast.LENGTH_SHORT).show();
                return;
            }
            button.setText("Copied");
            button.setContentDescription("Response copied");
            button.setCompoundDrawables(ui.icon(R.drawable.ic_checked,ACCENT,20),null,null,null);
            button.announceForAccessibility("Response copied");
            button.postDelayed(()->{
                button.setText("Copy");
                button.setContentDescription("Copy response");
                button.setCompoundDrawables(ui.icon(R.drawable.ic_copy,ACCENT,20),null,null,null);
            },1800);
        }
        private void read(LocalReport report){
            pending.setText("Checking "+report.title+"…");
            request.run(()->report.read(ui.a),answer->{
                if(answer==null){finishReply("I couldn’t open this report. Try again later.");return;}
                previous=PhoneHost.LOCAL?report.context():report.name();
                showAnswer(report.title,answer);
                var next=report.followUp(PhoneHost.LOCAL);
                if(next!=null){
                    followUp=suggestion(next);
                    thread.addView(followUp,ui.full(12));
                }
            });
        }
        private void showAnswer(String sourceTitle,LocalReport.Answer answer){
            showAnswer(sourceTitle,answer,null);
        }
        private void showAnswer(String sourceTitle,LocalReport.Answer answer,org.json.JSONArray sources){
            evidence=sources;
            renderAnswer(sourceTitle,answer);
            if(!temporary&&state==State.READY&&enabled()){
                memory.save(new AskMemory.Turn(System.currentTimeMillis(),activeQuestion,sourceTitle,answer,previous,evidence));
            }
        }
        private void renderAnswer(String sourceTitle,LocalReport.Answer answer){
            finishReply(answer.text(),answer.tip());
            String reply=answer.tip().isEmpty()?answer.text():answer.text()+"\n\n"+answer.tip();
            if(PhoneHost.LOCAL&&activeQuestion!=null){
                lastTurn="Previous user question: "+activeQuestion+"\nPrevious reply: "
                    +reply.substring(0,Math.min(reply.length(),900))+"\n";
            }
            var details=ui.text(answer.details(),SMALL,SOFT,false);
            details.setVisibility(View.GONE);
            var source=link(sourceTitle,R.drawable.ic_chevron,v->{
                boolean show=details.getVisibility()!=View.VISIBLE;
                details.setVisibility(show?View.VISIBLE:View.GONE);
                v.setStateDescription(show?"Expanded":"Collapsed");
                ((TextView)v).setCompoundDrawables(ui.icon(show?R.drawable.ic_down:R.drawable.ic_chevron,ACCENT,18),null,null,null);
                if(show)reveal(v);
            });
            source.setContentDescription("Source details · "+sourceTitle);
            source.setStateDescription("Collapsed");
            thread.addView(source,ui.full(2));
            thread.addView(details,ui.full(0));
        }
    }
}
