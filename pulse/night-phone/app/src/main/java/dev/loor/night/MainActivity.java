package dev.loor.night;
import android.Manifest;
import android.app.*;
import android.content.*;
import static dev.loor.night.NightUi.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.content.pm.PackageManager;

public final class MainActivity extends Activity {
    NightUi u;
    private LinearLayout pages,controls,footer,nav,imports,macSettings;
    private final LinearLayout[] tabs=new LinearLayout[3];
    private final ScrollView[] screens=new ScrollView[3];
    private int current=0;
    private ListenPolicy audio;
    private void remember(int mode,int days){
        audio=new ListenPolicy(mode,days);
        audio.save(getSharedPreferences("controls",0));
        refresh();
    }
    private boolean paired,pairing,styled,red;
    private TextView desc,remote,action,attention,healthHint,previewDetail,session;
    private long waitingSince;
    private int waiting;
    // Last night, read once per visit from records already on this phone.
    private LinearLayout lastNight,nightTiles;
    private String nightShown="";
    private long nightAsked;
    private boolean nightBusy;
    private Boolean workoutLiveStyle;
    private TextView clockLabel,delivery,deliver,pair;
    private dev.loor.brand.Digits clock;
    private LinearLayout connect,questions;
    private Reading sugarNow,pressureNow,weightNow;
    private GuestControl todayGuest,settingsGuest;
    private ReportFinder finder;
    private NightUi.Row follow;
    private LinearLayout weighIn,testTiming;
    private QnScale.Reading askedWeight,discarding;
    private MeterStore.Item askedTest;
    private int askedTests;
    private final Runnable discard=this::finishDiscard;
    private Runnable watchStatus;
    private NightUi.Row usage,replay,watchRow,series,skin,breathing,auto,extrasRow,share,samsung;
    private TextView retry;
    private Switch together;
    private EditText pin;
    private TextView scan;
    private String receiver;
    @Override protected void onActivityResult(int id,int result,Intent data){
        super.onActivityResult(id,result,data);
        if(result!=RESULT_OK||data==null)return;
        if(id==901&&!paired){
            receiver=data.getStringExtra("receiver");
            scan.setText("Code scanned. Tap to scan again");
            pin.setError(null);
        }else if(id==902&&data.getData()!=null){
            new Thread(()->{
                try{
                    SoundModel.install(this,data.getData());
                    runOnUiThread(()->Toast.makeText(this,"Model verified. Choose a listening mode.",Toast.LENGTH_LONG).show());
                }catch(Exception e){
                    runOnUiThread(()->Toast.makeText(this,"Choose the original YAMNet classifier",Toast.LENGTH_LONG).show());
                }
            }).start();
        }
    }

    private final Handler h=new Handler(Looper.getMainLooper());
    private final String[] choices={"No audio","Snoring clips","Full night"};
    private final String[] hints={"Only note when snoring may have happened.","Keep a few seconds around each possible snore.","Keep all the sound, about 920 MB for 8 hours."};
    private final String[] titles={"Today","Sleep","Settings"};
    private final int[] icons={R.drawable.ic_health,R.drawable.ic_moon,R.drawable.ic_sliders};
    private final int api=Build.VERSION.SDK_INT;
    private void visible(View v,boolean on){v.setVisibility(on?View.VISIBLE:View.GONE);}
    private void page(int n){
        current=n;
        for(int i=0;i<3;i++){
            boolean on=i==n;
            visible(screens[i],on);tabs[i].setSelected(on);
            int color=on?ACCENT:SOFT;
            ImageView badge=(ImageView)tabs[i].getChildAt(0);
            badge.setColorFilter(color);badge.setBackground(on?u.round(TINT,16):null);
            TextView label=(TextView)tabs[i].getChildAt(1);
            label.setTextColor(color);label.setTypeface(u.face(on));
        }
        visible(footer,n==1);refresh();
    }
    private LinearLayout screen(int n){
        ScrollView scroll=new ScrollView(this);screens[n]=scroll;
        scroll.setVerticalScrollBarEnabled(false);scroll.setFillViewport(true);
        LinearLayout body=u.stack(false);scroll.addView(body);
        // The tab bar already names the page on screen, so only TalkBack needs a title.
        scroll.setAccessibilityPaneTitle(titles[n]);
        pages.addView(scroll,u.size(-1,-1));return body;
    }
    private LinearLayout inset(LinearLayout parent){
        var v=u.stack(false);v.setPadding(u.dp(20),0,u.dp(20),u.dp(12));parent.addView(v,u.full(0));return v;
    }
    private TextView centered(LinearLayout l,String name,int sp,int color,boolean bold,int top){
        TextView t=u.text(name,sp,color,bold);t.setGravity(Gravity.CENTER);l.addView(t,u.full(top));return t;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);u=new NightUi(this);
        paired=PhoneHost.LOCAL||getSharedPreferences("mac",0).contains("token");
        audio=ListenPolicy.load(getSharedPreferences("controls",0));
        if(paired){if(PhoneHost.LOCAL)PressureSync.retry(this);Push.sync(this);CuffService.restore(this);}
        MeterService.restore(this);
        GymStore.loadUnits(this);
        GymService.restore(this);
        EcgService.restore(this);
        ScaleService.restore(this);
        RingService.restore(this);
        // Readings are on this screen, so keep it out of screenshots and the recent apps list.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root=u.stack(false);u.insets(root);
        LinearLayout header=u.stack(true);u.pad(header,20,4);header.setMinimumHeight(u.dp(56));
        header.addView(logo());
        TextView title=u.text("BodyReadout",20,INK,true);title.setLetterSpacing(-.02f);
        var word=u.size(0,-2);word.weight=1;word.leftMargin=u.dp(10);header.addView(title,word);
        // Silent while everything works.
        attention=u.badge("",WARN);
        var alert=u.stack(true);alert.setMinimumHeight(u.dp(48));alert.addView(attention);
        alert.setOnClickListener(v->{page(0);screens[0].smoothScrollTo(0,0);});u.asButton(alert);
        header.addView(alert);root.addView(header,u.full(0));
        u.hairline(root);
        pages=u.stack(false);root.addView(pages,new LinearLayout.LayoutParams(-1,0,1));
        footer=u.stack(false);root.addView(footer,u.full(0));
        u.hairline(footer);
        var footerInner=u.stack(false);footerInner.setPadding(u.dp(20),u.dp(8),u.dp(20),u.dp(8));
        footer.addView(footerInner,u.full(0));
        today(inset(screen(0)));tonight(inset(screen(1)),footerInner);settings(inset(screen(2)));
        if(b!=null)openSettings(b.getString("settingsPage"));
        u.hairline(root);
        nav=u.stack(true);nav.setBackgroundColor(CARD);u.pad(nav,8,6);
        for(int i=0;i<3;i++){
            final int index=i;var tab=u.stack(false);tabs[i]=tab;tab.setGravity(Gravity.CENTER);u.pad(tab,0,4);
            tab.setMinimumHeight(u.dp(52));
            ImageView glyph=u.image(icons[i],SOFT,24);u.pad(glyph,20,4);tab.addView(glyph,u.size(u.dp(64),u.dp(32)));
            centered(tab,titles[i],14,SOFT,true,4);
            u.ripple(tab,0,14);u.asButton(tab);tab.setOnClickListener(v->{if(current==index){if(index==2)openSettings(null);screens[index].smoothScrollTo(0,0);}else page(index);});
            nav.addView(tab,new LinearLayout.LayoutParams(0,-2,1));
        }
        root.addView(nav,u.full(0));setContentView(root);page(b==null?(getIntent().getBooleanExtra("sleep",false)?1:0):b.getInt("tab",0));
        if(api>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,()->{if(!closeSettings()){if(current!=0)page(0);else finish();}});
    }
    // Only pre-33 Android dispatches this fallback. Newer devices use the callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){if(closeSettings())return;if(current!=0)page(0);else super.onBackPressed();}
    @Override public void onSaveInstanceState(Bundle out){
        out.putString("settingsPage",settingsPage);
        out.putInt("tab",current);super.onSaveInstanceState(out);
    }
    private ImageView logo(){
        var v=new ImageView(this);v.setImageResource(R.drawable.logo);v.setLayoutParams(u.size(u.dp(32),u.dp(32)));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return v;
    }
    /** One sleek line of the LCD display: title & timestamp on the left, seven-segment readout + unit + chevron on the right. */
    private final class Reading {
        final String name;final TextView when,unit;final dev.loor.brand.Digits digits;final LinearLayout box;
        Reading(LinearLayout glass,String name,Class<?> screen){
            this.name=name;
            if(glass.getChildCount()>0){
                View line=new View(MainActivity.this);line.setBackgroundColor(GLASS_EDGE);
                var slp=u.size(-1,Math.max(1,u.dp(1)));slp.leftMargin=slp.rightMargin=u.dp(14);
                glass.addView(line,slp);
            }
            box=u.stack(true);u.pad(box,14,8);box.setMinimumHeight(u.dp(56));
            var words=u.stack(false);words.addView(u.text(name,16,GLASS_INK,true));
            when=u.text("",13,GLASS_INK,false);words.addView(when,u.full(2));
            box.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            var number=u.stack(true);number.setGravity(Gravity.END|Gravity.BOTTOM);
            digits=u.digits(30,SEGMENT);number.addView(digits,u.size(-2,-2));
            unit=u.text("",13,GLASS_INK,true);
            var ulp=u.size(-2,-2);ulp.leftMargin=u.dp(5);ulp.bottomMargin=u.dp(2);
            number.addView(unit,ulp);
            var lp=u.size(-2,-2);lp.leftMargin=u.dp(8);box.addView(number,lp);
            var arrow=u.image(R.drawable.ic_chevron,GLASS_INK,16);
            var end=u.size(u.dp(16),u.dp(16));end.leftMargin=u.dp(6);box.addView(arrow,end);
            u.asButton(box);u.ripple(box,0,12,GLASS_INK);
            box.setOnClickListener(v->startActivity(new Intent(MainActivity.this,screen)));
            glass.addView(box,u.full(0));
        }
        void show(Latest.Reading r,String empty,String units){
            digits.set(r==null?empty:r.value());
            u.set(when,r==null?"No reading":Latest.shortWhen(MainActivity.this,r.at()));
            u.set(unit,units);
            box.setContentDescription(name+". "+(r==null?"No reading yet":
                r.value().replace("/"," over ")+" "+units+". "+Latest.when(MainActivity.this,r.at())));
        }
    }
    private LinearLayout workoutCard;
    private TextView workoutTitle,workoutTime,workoutMetrics,workoutStatus,workoutAction;
    private ImageView workoutOpen;
    private void today(LinearLayout body){
        workoutCard=u.group(body,10);
        u.pad(workoutCard,16,12);
        u.asButton(workoutCard);
        var workoutTop=u.stack(true);
        workoutTitle=u.text("",BODY,INK,true);
        workoutTitle.setCompoundDrawables(u.icon(R.drawable.ic_workout,ACCENT,22),null,null,null);
        workoutTitle.setCompoundDrawablePadding(u.dp(8));
        workoutTop.addView(workoutTitle,new LinearLayout.LayoutParams(0,-2,1));
        workoutStatus=u.badge("",ACCENT);
        var wslp=u.size(-2,-2);wslp.leftMargin=u.dp(8);
        workoutTop.addView(workoutStatus,wslp);
        workoutOpen=u.image(R.drawable.ic_chevron,SOFT,18);
        var open=u.size(u.dp(18),u.dp(18));open.leftMargin=u.dp(4);workoutTop.addView(workoutOpen,open);
        workoutCard.addView(workoutTop,u.full(0));
        workoutTime=u.text("",TITLE,INK,true);
        workoutMetrics=u.text("",BODY,INK,false);
        boolean beside=u.roomy();
        var numbers=u.stack(beside);workoutCard.addView(numbers,u.full(8));
        numbers.addView(workoutTime,u.size(-2,-2));
        var metrics=beside?new LinearLayout.LayoutParams(0,-2,1):u.full(4);
        if(beside)metrics.leftMargin=u.dp(14);
        numbers.addView(workoutMetrics,metrics);
        workoutCard.setOnClickListener(v->{
            if(GymService.display.live())startActivity(new Intent(this,DevicesActivity.class).putExtra("gym",true));
        });
        todayGuest=new GuestControl(u,body,true);
        connect=u.group(body,10);u.pad(connect,16,14);
        connect.addView(u.text("Connect your Mac",SECTION,INK,true),u.full(0));
        u.note(connect,"Scan the code, then type its eight digits.",6);
        scan=u.button("Scan the code on your Mac",false);
        scan.setOnClickListener(v->startActivityForResult(new Intent(this,PairScan.class),901));
        connect.addView(scan,u.full(14));
        pin=u.field("Then type the 8-digit code");pin.setSingleLine(true);
        pin.setInputType(18);pin.setGravity(Gravity.CENTER);pin.setTextSize(NightUi.SECTION);
        pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8)});
        connect.addView(pin,u.full(10));
        pair=u.button("Connect",true);pair.setOnClickListener(v->pair());connect.addView(pair,u.full(10));

        questions=u.group(body,10);u.pad(questions,16,12);
        weighIn=u.stack(false);questions.addView(weighIn,u.full(0));
        testTiming=u.stack(false);questions.addView(testTiming,u.full(0));

        u.heading(body,"Latest readings",false);
        var glass=u.glass(body,8);
        sugarNow=new Reading(glass,"Blood sugar",SugarActivity.class);
        pressureNow=new Reading(glass,"Blood pressure",CuffActivity.class);
        weightNow=new Reading(glass,"Weight",ScaleActivity.class);
        delivery=u.note(body,"",8);
        deliver=u.button(PhoneHost.LOCAL?"Try again":"Send to Mac now",false);
        deliver.setOnClickListener(v->{PressureSync.retry(this);Toast.makeText(this,"Trying again",Toast.LENGTH_SHORT).show();});
        body.addView(deliver,u.full(8));

        var first=u.actionLine(body,12,320);
        var second=u.actionLine(body,8,320);
        workoutAction=u.shortcut(first,R.drawable.ic_workout,"Workout",ACCENT,false,
            v->startActivity(new Intent(this,DevicesActivity.class).putExtra("gym",true)));
        u.shortcut(first,R.drawable.ic_food,"Log meal",dark()?0xff8fe0bf:0xff17654f,false,
            v->startActivity(new Intent(this,MealActivity.class)));
        u.shortcut(second,R.drawable.ic_glucose,"Log glucose",dark()?0xffd8bbff:0xff6a4191,false,
            v->startActivity(new Intent(this,GlucoseActivity.class)));
        u.shortcut(second,R.drawable.ic_breath,"Breathing",dark()?0xff83d9ec:0xff106678,false,v->{
            if(!paired){Toast.makeText(this,"Connect your Mac first",Toast.LENGTH_LONG).show();screens[0].smoothScrollTo(0,0);return;}
            if(Listen.running){Toast.makeText(this,"Stop listening first",Toast.LENGTH_LONG).show();return;}
            startActivity(new Intent(this,BreathActivity.class));
        });
        finder=new ReportFinder(u,body,NanoClient::new);
        if(PhoneHost.LOCAL)u.row(u.group(body,10),R.drawable.ic_watch,ACCENT,"All-day heart rate",
            "Last 24 hours",v->startActivity(new Intent(this,DayPulseActivity.class)));
        watchStatus=PhoneHost.controls(u,body);
    }
    private TextView choice(LinearLayout line,String label,int icon,boolean primary,Runnable action){
        var b=u.button(label,icon,primary);b.setOnClickListener(v->action.run());
        boolean across=line.getOrientation()==LinearLayout.HORIZONTAL;
        var lp=across?new LinearLayout.LayoutParams(0,-1,1):u.full(line.getChildCount()==0?0:10);
        if(across&&line.getChildCount()>0)lp.leftMargin=u.dp(10);
        line.addView(b,lp);return b;
    }
    /** Answers right here. A discarded weigh-in can be brought back for a few seconds. */
    private void askWeight(){
        var item=discarding!=null?discarding:ScaleStore.get(this).review();
        visible(weighIn,item!=null);
        if(item==null){askedWeight=null;return;}
        if(item.equals(askedWeight))return;
        askedWeight=item;
        weighIn.removeAllViews();
        weighIn.addView(u.text(discarding==null?"Is this you?":"Weigh-in discarded",BODY,INK,true),u.full(0));
        weighIn.addView(u.text(Latest.mass(this,item.weight())+"  ·  "+Latest.when(this,item.at()),BODY,SOFT,false),u.full(4));
        var line=u.actionLine(weighIn,12,300);
        if(discarding!=null){
            choice(line,"Undo",R.drawable.ic_back,false,()->{
                h.removeCallbacks(discard);discarding=null;askedWeight=null;refresh();
            });
            return;
        }
        choice(line,"Yes, save",R.drawable.ic_checked,true,()->{
            ScaleStore.get(this).answer(item,true);
            ScaleService.prompt(this);PressureSync.retry(this);refresh();
        });
        choice(line,"Not me",R.drawable.ic_close,false,()->{
            discarding=item;askedWeight=null;h.postDelayed(discard,6000);refresh();
        });
    }
    private void finishDiscard(){
        h.removeCallbacks(discard);
        if(discarding==null)return;
        ScaleStore.get(this).answer(discarding,false);
        discarding=null;askedWeight=null;
        ScaleService.prompt(this);refresh();
    }
    private void askTiming(){
        var store=MeterStore.get(this);
        int open=store.missing();
        var newest=store.rows(true,1);
        visible(testTiming,!newest.isEmpty());
        if(newest.isEmpty()){askedTest=null;return;}
        var item=newest.get(0);
        if(askedTest!=null&&askedTest.id()==item.id()&&askedTests==open)return;
        askedTest=item;askedTests=open;
        testTiming.removeAllViews();
        var all=Glucose.Timing.values();
        boolean[] answered={false};
        java.util.function.Consumer<Glucose.Timing> answer=timing->{
            if(answered[0])return;
            answered[0]=true;
            var app=getApplicationContext();
            MeterStore.worker.execute(()->{
                MealPrompt.answer(app,item.id(),timing);
                h.post(this::refresh);
            });
        };
        var top=u.stack(true);testTiming.addView(top,u.full(0));
        var words=u.stack(false);top.addView(words,new LinearLayout.LayoutParams(0,-2,1));
        words.addView(u.text("Before or after food?",BODY,INK,true),u.full(0));
        words.addView(u.text(item.value()+" mg/dL  ·  "+Latest.when(this,item.at()),SMALL,SOFT,false),u.full(3));
        var unsure=u.text(Glucose.Timing.UNSURE.label,SMALL+1,ACCENT,true);
        unsure.setGravity(Gravity.CENTER);unsure.setMinHeight(u.dp(48));u.pad(unsure,14,8);
        u.rippleCard(unsure,CARD,14,LINE,Math.max(1,u.dp(1)),ACCENT);u.asButton(unsure);
        unsure.setOnClickListener(v->answer.accept(Glucose.Timing.UNSURE));
        var end=u.size(-2,-2);end.leftMargin=u.dp(10);top.addView(unsure,end);
        var known=java.util.Arrays.stream(all).filter(t->t!=Glucose.Timing.UNSURE).toArray(Glucose.Timing[]::new);
        u.choicePills(testTiming,10,java.util.Arrays.stream(known).map(t->t.label).toArray(String[]::new),-1,
            k->answer.accept(known[k]));
        if(open>1){
            var more=u.button((open-1)+" more",false);
            more.setOnClickListener(v->startActivity(new Intent(this,MeterActivity.class).putExtra("inbox",true)));
            testTiming.addView(more,u.full(10));
        }
    }
    private void updateToday(){
        long now=SystemClock.elapsedRealtime();
        var workout=GymService.display;
        u.set(workoutAction,workout.live()?"View workout":GymService.active?"Recorder":"Workout");
        visible(workoutCard,workout.live()||workout.recent(now));
        if(workoutCard.getVisibility()==View.VISIBLE){
            boolean live=workout.live();
            if(workoutLiveStyle==null||workoutLiveStyle!=live){
                workoutLiveStyle=live;
                if(live)u.rippleCard(workoutCard,CARD,18,LINE,Math.max(1,u.dp(1)),ACCENT);
                else workoutCard.setBackground(u.round(CARD,18,LINE,Math.max(1,u.dp(1))));
            }
            u.set(workoutTitle,workout.name());
            u.styleBadge(workoutStatus,workout.status(now),live?ACCENT:SOFT);
            workoutTime.setTextSize(live?TITLE:BODY);
            u.set(workoutTime,workout.time(now));
            u.set(workoutMetrics,workout.readings(now));
            visible(workoutMetrics,workoutMetrics.length()>0);
            visible(workoutOpen,live);
            workoutCard.setClickable(live);
            workoutCard.setFocusable(live);
        }
        if(watchStatus!=null)watchStatus.run();
        visible(connect,!paired);scan.setEnabled(!pairing);pair.setEnabled(!pairing);u.set(pair,pairing?"Connecting…":"Connect");
        sugarNow.show(Latest.get(this,"glucose"),"---","mg/dL");
        pressureNow.show(Latest.get(this,"pressure"),"---/--","mmHg");
        weightNow.show(Latest.weight(this),"---.-",Latest.pounds(this)?"lb":"kg");
        long clock=SystemClock.elapsedRealtime();
        int n=PressureSync.waiting(this);
        // A reading that is still on its way is not a problem yet.
        if(n==0)waitingSince=0;else if(waitingSince==0)waitingSince=clock;
        boolean stuck=n>0&&paired&&clock-waitingSince>20000;
        waiting=stuck?n:0;
        u.set(delivery,(n==1?"1 entry":n+" entries")+(PhoneHost.LOCAL?" not saved to your history yet":" waiting for your Mac"));
        visible(delivery,stuck);visible(deliver,stuck);
        delivery.setTextColor(WARN);
        askWeight();askTiming();
        boolean both=askedWeight!=null&&askedTest!=null;
        testTiming.setPadding(0,both?u.dp(14):0,0,0);
        visible(questions,askedWeight!=null||askedTest!=null);
    }
    private void tonight(LinearLayout main,LinearLayout footerInner){
        lastNight=u.group(main,10);u.pad(lastNight,16,12);visible(lastNight,false);
        lastNight.addView(u.text("Last night",BODY,INK,true),u.full(0));
        nightTiles=u.stack(false);lastNight.addView(nightTiles,u.full(0));
        u.rippleCard(lastNight,CARD,18,LINE,Math.max(1,u.dp(1)),ACCENT);
        u.asButton(lastNight);lastNight.setOnClickListener(v->PhoneHost.openDashboard(this,"overview"));
        var glass=u.glass(main,10);u.pad(glass,18,14);glass.setGravity(Gravity.CENTER_HORIZONTAL);
        // Beside a bed in the dark, light the digits rather than the whole panel.
        boolean dim=NightUi.dark();int lit=dim?GLASS:SEGMENT,words=dim?INK:GLASS_INK;
        if(dim)glass.setBackground(u.round(CARD,18,LINE,Math.max(1,u.dp(1))));
        clock=u.digits(60,lit);glass.addView(clock,u.size(-2,-2));
        clockLabel=centered(glass,"",NightUi.BODY,words,true,10);
        desc=centered(glass,"",NightUi.SMALL,words,false,4);
        controls=u.group(main,16);
        if(PhoneHost.LOCAL)
            follow=u.row(controls,R.drawable.ic_moon,ACCENT,"Follow watch","Watch sleep starts the phone",v->followWatch());
        watchRow=u.row(controls,R.drawable.ic_watch,ACCENT,"Record with my watch","The phone starts the watch",null);
        together=u.toggle();together.setContentDescription("Start and stop the watch with the phone");
        together.setChecked(getSharedPreferences("controls",0).getBoolean("together",false));
        watchRow.addView(together);u.ripple(watchRow,0,12);watchRow.setOnClickListener(v->together.toggle());
        together.setOnCheckedChangeListener((v,on)->{
            getSharedPreferences("controls",0).edit().putBoolean("together",on).apply();refresh();
        });
        replay=u.row(controls,R.drawable.ic_waves,ACCENT,"Keep sound","",v->keepSound());
        remote=u.note(main,"",14);
        session=u.note(main,"",12);
        screens[1].setOverScrollMode(View.OVER_SCROLL_NEVER);
        action=u.button("",true);action.setOnClickListener(v->{if(paired)tap();else page(0);});
        footerInner.addView(action,u.full(0));
    }
    /** What to keep, then for how long. Backing out of the second question keeps the days you had. */
    private void keepSound(){
        u.choose(PhoneHost.LOCAL?"Keep sound on this phone?":"Keep sound on your Mac?",choices,hints,audio.mode,i->{
            remember(i,audio.days);
            if(i!=0)u.choose("Delete sound after",new String[]{"1 day","7 days","30 days"},null,
                audio.days==1?0:audio.days==7?1:2,k->remember(audio.mode,new int[]{1,7,30}[k]));
        });
    }
    private void showNight(boolean active){
        visible(lastNight,PhoneHost.LOCAL&&!active&&!nightShown.isEmpty());
        long now=SystemClock.elapsedRealtime();
        if(!PhoneHost.LOCAL||active||nightBusy||nightAsked>0&&now-nightAsked<600000)return;
        nightBusy=true;nightAsked=now;
        var app=getApplicationContext();
        new Thread(()->{
            String text="";
            try{text=PhoneHost.call(app,"last_night");}catch(RuntimeException ignored){}
            String found=text;
            h.post(()->{
                nightBusy=false;
                if(isDestroyed()||found.equals(nightShown))return;
                nightShown=night(found)?found:"";
                refresh();
            });
        },"Last night").start();
    }
    private boolean night(String text){
        nightTiles.removeAllViews();
        if(text.isEmpty())return false;
        var tiles=new java.util.ArrayList<String[]>();
        try{
            var data=new org.json.JSONObject(text);
            int asleep=data.optInt("asleep");
            if(asleep>0)tiles.add(new String[]{asleep/60+"h "+asleep%60+"m","Asleep"});
            if(data.has("pulse"))tiles.add(new String[]{Math.round(data.getDouble("pulse"))+" bpm","Pulse"});
            if(data.has("oxygen"))tiles.add(new String[]{Math.round(data.getDouble("oxygen"))+"%","Avg. oxygen"});
            if(data.has("snoring"))tiles.add(new String[]{Math.round(data.getDouble("snoring"))+" min","Possible snoring"});
        }catch(org.json.JSONException e){return false;}
        LinearLayout line=null;
        // Four across needs the width for "12h 45m". Otherwise two and two.
        int columns=u.roomy()&&getResources().getConfiguration().screenWidthDp>=390?4:2;
        for(int i=0;i<tiles.size();i++){
            if(i%columns==0){line=u.stack(true);line.setGravity(Gravity.TOP);nightTiles.addView(line,u.full(8));}
            var tile=u.stack(false);
            tile.addView(u.text(tiles.get(i)[0],SECTION,INK,true),u.full(0));
            tile.addView(u.text(tiles.get(i)[1],14,SOFT,false),u.full(3));
            line.addView(tile,new LinearLayout.LayoutParams(0,-2,1));
        }
        return !tiles.isEmpty();
    }
    private void device(Class<?> screen,boolean needsMac){
        if(needsMac&&!paired){Toast.makeText(this,"Connect your Mac first",Toast.LENGTH_LONG).show();page(0);return;}
        startActivity(new Intent(this,screen));
    }
    private Switch toggle(NightUi.Row row,String description,boolean on,java.util.function.Consumer<Boolean> change){
        Switch v=u.toggle();v.setContentDescription(description);v.setChecked(on);
        row.addView(v);u.ripple(row,0,12);row.setOnClickListener(x->v.toggle());
        v.setOnCheckedChangeListener((x,now)->change.accept(now));return v;
    }
    private LinearLayout settingsIndex;
    private final java.util.Map<String,LinearLayout> settingsPages=new java.util.HashMap<>();
    private String settingsPage;
    /** Shows one page of settings, or the list of them. */
    private void openSettings(String key){
        settingsPage=settingsPages.containsKey(key)?key:null;
        visible(settingsIndex,settingsPage==null);
        settingsPages.forEach((name,view)->visible(view,name.equals(settingsPage)));
        screens[2].scrollTo(0,0);
    }
    private boolean closeSettings(){
        if(current!=2||settingsPage==null)return false;
        openSettings(null);return true;
    }
    private LinearLayout settingsPage(LinearLayout parent,String title){
        var view=u.stack(false);parent.addView(view,u.full(0));visible(view,false);
        view.setAccessibilityPaneTitle(title);
        var head=u.stack(true);head.setPadding(0,u.dp(4),0,0);
        head.addView(u.iconButton(R.drawable.ic_back,ACCENT,"Back to settings",()->openSettings(null)));
        var name=u.text(title,SECTION,INK,true);name.setAccessibilityHeading(true);
        var lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=u.dp(4);head.addView(name,lp);
        view.addView(head,u.full(0));
        settingsPages.put(title,view);return view;
    }
    private NightUi.Row settingsRow(LinearLayout list,int icon,String title){
        return u.row(list,icon,ACCENT,title,"",v->openSettings(title));
    }
    private void settings(LinearLayout parent){
        settingsIndex=u.stack(false);parent.addView(settingsIndex,u.full(0));
        macSettings=u.group(settingsIndex,10);
        u.row(macSettings,R.drawable.ic_laptop,ACCENT,"Your Mac","",null);
        var index=u.group(settingsIndex,10);
        u.row(index,R.drawable.ic_link,ACCENT,"Devices","",v->device(DevicesActivity.class,false));
        PhoneHost.server(u,index);
        settingsRow(index,R.drawable.ic_ask,"AI assistants");
        samsung=settingsRow(index,R.drawable.ic_health,"Samsung Health");
        settingsRow(index,R.drawable.ic_clock,"Automatic tracking");
        usage=u.row(index,R.drawable.ic_phone,ACCENT,"Phone use","",v->device(UsageActivity.class,true));
        settingsGuest=GuestControl.listed(u,index);
        u.row(index,R.drawable.ic_shield,ACCENT,"Health data privacy","",v->startActivity(new Intent(this,HealthPrivacy.class)));
        u.note(settingsIndex,"Not a medical device. Can’t detect sleep apnea. Saved sound is encrypted.\nVersion "
            +BuildConfig.VERSION_NAME+" ("+BuildConfig.VERSION_CODE+")",12);

        var body=settingsPage(parent,"AI assistants");
        var assistants=u.group(body,10);
        var ai=u.row(assistants,R.drawable.ic_ask,ACCENT,"Gemini Nano · On this phone","",null);
        finder.settings(ai);
        toggle(ai,"Use this phone’s Gemini Nano",finder.enabled(),finder::enable);
        u.note(assistants,"Gemini Nano reads your questions and records on this phone. Google’s ML Kit collects usage and performance metrics.",0)
            .setPadding(u.dp(16),0,u.dp(16),u.dp(12));
        finder.setupButton(body);
        var more=u.group(body,10);
        toggle(u.row(more,R.drawable.ic_shield,ACCENT,"Remember last chat",
            "Encrypted on this phone. Turning it off clears it.",null),
            "Remember last chat",finder.memory.enabled(),finder.memory::enable);
        if(PhoneHost.LOCAL)PhoneHost.assistantClients(u,more);

        body=settingsPage(parent,"Samsung Health");
        healthHint=u.note(body,"",8);
        if(api>=34){
            var sync=u.group(body,10);
            auto=u.row(sync,R.drawable.ic_refresh,ACCENT,"Import nights automatically","",v->toggleSync());
            breathing=u.row(sync,R.drawable.ic_breath,ACCENT,"Breathing rate","",v->breathAccess());
            extrasRow=u.row(sync,R.drawable.ic_list,ACCENT,"Other readings","Sleep stages, HRV and more",v->extras());
            share=u.row(sync,R.drawable.ic_shield,ACCENT,"What Samsung Health shares","",v->sharing());
            previewDetail=u.row(sync,R.drawable.ic_oxygen,ACCENT,"Preview blood oxygen","",v->startActivity(new Intent(this,OxygenActivity.class))).detail;
            imports=u.stack(false);body.addView(imports,u.full(0));
            LinearLayout sdk=u.group(imports,10);
            series=u.row(sdk,R.drawable.ic_oxygen,ACCENT,"Detailed blood oxygen","",v->SamsungSeries.OXYGEN.choose(this));
            skin=u.row(sdk,R.drawable.ic_temperature,ACCENT,"Skin temperature","",v->SamsungSeries.SKIN.choose(this));
            retry=u.button("Check now",false);
            retry.setOnClickListener(v->{
                if(OxygenJob.ready(this)){
                    OxygenJob.prefs(this).edit().putString("state",(PhoneHost.LOCAL?"Check requested":"Check requested · Waiting for Wi-Fi")).apply();
                    OxygenJob.request(this);refresh();
                }else if(OxygenJob.enabled(this))permissionStep();else toggleSync();
            });
            body.addView(retry,u.full(10));
        }else healthHint.setText("Needs Android 14 or later.");

        body=settingsPage(parent,"Automatic tracking");
        var help=u.group(body,10);
        toggle(u.row(help,R.drawable.ic_watch,ACCENT,"Heart rate during workouts","From your watch",null),
            "Automatic workout heart rate",WorkoutRelay.enabled(this),on->{
                getSharedPreferences("controls",0).edit().putBoolean("workoutRelay",on).apply();WorkoutRelay.refresh(this);
            });
        toggle(u.row(help,R.drawable.ic_clock,ACCENT,"Stop when I wake up","Using your phone ends the night",null),
            "Use morning phone activity to help stop Night",MorningApp.enabled(this),on->MorningApp.enable(this,on));
    }
    private String concise(String s){
        return s.replaceAll("(\\d{4})-(\\d{2})-(\\d{2}) · ", "$2/$3 · ").replace("Mac saved ","Saved ").replace(" · ","  ·  ");
    }
    /** Every connection says the same three things: On, Off or Fix. */
    private void status(NightUi.Row row,boolean on,boolean broken){
        row.state(!on?"Off":broken?"Fix":"On",on&&broken?WARN:on?ACCENT:SOFT);
    }
    private void updateHealth(boolean active){
        boolean sharing=UsageLog.enabled(this);
        status(usage,sharing,!UsageLog.allowed(this));
        if(api<34)return;
        SharedPreferences sync=OxygenJob.prefs(this);
        boolean enabled=OxygenJob.enabled(this), ready=OxygenJob.ready(this);
        status(samsung,enabled,!ready);
        visible(imports,paired&&BuildConfig.HAS_SAMSUNG);breathing.show(paired);extrasRow.show(paired);auto.show(paired);visible(retry,paired);
        boolean oxygen=sync.getBoolean("samsungSeries",false),thermal=sync.getBoolean("samsungSkin",false);
        boolean breath=Extras.active(this,2);
        String state=OxygenJob.status(this);
        String[] checks=state.split("\n",2);
        boolean dated=checks[0].matches("^\\d{2}:\\d{2}.*");
        u.set(healthHint,!paired?"Connect your Mac on the Today screen first.":active?"Stop listening to change these.":ready&&dated?"Last checked at "+checks[0].substring(0,5)+".":state);
        status(series,oxygen,!ready);
        status(skin,thermal,!ready);
        series.subtitle(concise(sync.getString("seriesState","Overnight intervals and ranges")));
        skin.subtitle(concise(sync.getString("skinState","Overnight intervals in °C")));
        boolean requested=sync.getBoolean("respiration",false);
        status(breathing,breath||requested,!breath);
        breathing.subtitle(breath?sync.getString("rrState","Waiting for Health Connect"):requested?"Check permissions":"Breaths per minute while asleep");
        u.set(previewDetail,dated&&paired?checks[0].substring(5).replaceFirst("^[ ·]+","")+(checks.length==2?"\n"+checks[1]:""):"See the numbers before importing");
        status(auto,enabled,!ready);
        auto.subtitle(enabled?(PhoneHost.LOCAL?"":"Over Wi-Fi"):"");
        for(NightUi.Row row:new NightUi.Row[]{series,skin,breathing,auto,share,extrasRow})row.lock(active);
        boolean pending=state.startsWith("Check requested")&&ready;
        u.set(retry,!enabled?"Turn on":!ready?"Review permissions":pending?(PhoneHost.LOCAL?"Checking…":"Waiting for Wi-Fi…"):"Check now");
        retry.setEnabled(!active&&!pending);retry.setAlpha(retry.isEnabled()?1:.75f);
    }
    private void refresh(){
        boolean active=Listen.running;
        int mode=active?Listen.audioMode:audio.mode;
        int days=active?Listen.retention:audio.days;
        visible(controls,paired);visible(macSettings,!PhoneHost.LOCAL);
        ((NightUi.Row)macSettings.getChildAt(0)).subtitle(paired?"Connected":"Connect it on the Today screen");
        if(current==0){todayGuest.refresh();updateToday();}
        u.styleBadge(attention,!paired?"Not connected":waiting>0?waiting+" waiting":"",WARN);
        ((View)attention.getParent()).setVisibility(attention.getVisibility());
        if(current==0)return;
        if(current==2){settingsGuest.refresh();updateHealth(active);return;}
        showNight(active);
        boolean following=Listen.following();
        if(follow!=null){
            follow.state(following?"On":"Off",following?ACCENT:SOFT);
            follow.subtitle(following?"No audio saved":"Watch sleep starts the phone");
            follow.lock(active&&!following||Listen.finishing);
            watchRow.show(!following);
            replay.show(!following);
        }
        replay.subtitle(choices[mode]+(mode==0?"":" · "+days+(days==1?" day":" days")));
        together.setEnabled(!active);watchRow.lock(active);replay.lock(active);
        boolean watch=together.isChecked();
        boolean finishing=active&&Listen.finishing;
        boolean recent=Listen.good+Listen.missing>0;
        String headline="Ready for tonight",digits=android.text.format.DateFormat.format(
            android.text.format.DateFormat.is24HourFormat(this)?"H:mm":"h:mm",new java.util.Date()).toString();
        String detail="Plug in by the bed";
        if(!paired){headline="Not connected yet";detail="";}
        else if(active){
            long sec=Math.max(0,(SystemClock.elapsedRealtime()-Listen.since)/1000);
            digits=String.format(java.util.Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60);
            headline=finishing?"Finishing":"Listening";
            detail=Listen.message.equals("Listening")?"You can turn the screen off":Listen.message;
        }else if(following){
            headline=PhoneHost.watchReady()?"Waiting for watch":"Waiting for connection";
            detail=PhoneHost.watchReady()?"Microphone off"
                    :"Microphone off · Bring the watch nearby";
        }else if(!Listen.message.equals("Ready to start")){
            if(recent){headline="Night finished";if(!Listen.message.equals("Listening stopped"))detail=Listen.message;}
            else if(!Listen.message.equals("Listening stopped"))headline=Listen.message;
        }
        clock.set(digits);clock.setContentDescription(digits);u.set(clockLabel,headline);u.set(desc,detail);visible(desc,!detail.isEmpty());
        String call=following?(active?"Stop listening and turn off":"Turn off Follow watch"):!paired?"Connect your Mac":finishing?"Finishing…":active?(watch?"Stop night":"Stop listening"):(watch?"Start night":"Start listening");
        if(!styled||red!=active||!android.text.TextUtils.equals(call,action.getContentDescription())){
            styled=true;red=active;
            int fill=active?STOP:following?TINT:ACCENT;
            int ink=active?ON_STOP:following?INK:ON_ACCENT;
            u.ripple(action,fill,16,ink);action.setTextColor(ink);
            android.text.SpannableString label=new android.text.SpannableString("   "+call);
            label.setSpan(new android.text.style.ImageSpan(u.icon(!paired?R.drawable.ic_link:active?R.drawable.ic_stop:following?R.drawable.ic_moon:R.drawable.ic_mic,ink,22),android.text.style.ImageSpan.ALIGN_CENTER),0,1,0);
            action.setText(label);action.setContentDescription(call);
        }
        action.setEnabled(!finishing);
        String remoteState=WatchControl.status;
        u.set(remote,remoteState);visible(remote,paired&&!remoteState.isEmpty());
        String progress="";
        if(paired&&(active||recent)){
            String[] pending=Push.out(this).list((d,n)->n.endsWith(".json"));
            int count=pending==null?0:pending.length;
            ReplayUpload upload=Listen.upload;
            progress="Sound checked "+Listen.good+" times"+(Listen.missing>0?", missed "+Listen.missing:"")+".\n"+
                (count>0?count+" results waiting. ":"")+Push.status+(upload==null?"":"\n"+upload.status());
        }
        u.set(session,progress);visible(session,!progress.isEmpty());
    }
    void launch(ListenPolicy selected){
        if(Listen.running)return;
        if(lowBattery())return;
        startForegroundService(new Intent(this,Listen.class).putExtra("watch",together.isChecked())
            .putExtra("audio",selected.mode).putExtra("days",selected.days));
    }
    private boolean lowBattery(){
        if(!ListenPolicy.lowBattery(this))return false;
        Toast.makeText(this,"Start charging or wait until the battery is above 15%",Toast.LENGTH_LONG).show();
        return true;
    }
    @android.annotation.TargetApi(34)
    void sharing(){
        Intent permissions=new Intent(android.health.connect.HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS)
            .putExtra(Intent.EXTRA_PACKAGE_NAME,OxygenReader.SOURCE);
        try{startActivity(permissions);}
        catch(RuntimeException ex){
            try{startActivity(new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"));}
            catch(RuntimeException ignore){Toast.makeText(this,"Open Health Connect in Samsung Health settings",Toast.LENGTH_LONG).show();}
        }
    }
    private void pair(){
        if(receiver==null){Toast.makeText(this,"Scan the code on your Mac first",Toast.LENGTH_LONG).show();return;}
        String code=pin.getText().toString().trim();if(!code.matches("[0-9]{8}")){pin.setError("Type all eight digits");return;}
        pairing=true;refresh();
        new Thread(()->{
            try{Push.pair(this,code,receiver);runOnUiThread(()->{pairing=false;paired=true;WorkoutRelay.refresh(this);PressureSync.retry(this);Latest.refresh(this);pin.setText("");refresh();});}
            catch(Exception ex){runOnUiThread(()->{pairing=false;refresh();pin.setError("Check the code, and that both are on your home Wi-Fi");});}
        }).start();
    }
    private void offerModel(){
            new AlertDialog.Builder(this).setTitle("Add the sound classifier")
                .setMessage("Download Google’s YAMNet file once, then return here to select it. Sound analysis runs on your phone.")
                .setPositiveButton("Choose file",(d,i)->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),902))
                .setNeutralButton("Download",(d,i)->startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(
                    "https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite"))))
                .setNegativeButton("Cancel",null).show();
    }
    private void followWatch(){
        if(Listen.following()){tap();return;}
        if(Listen.running||!PhoneHost.LOCAL)return;
        if(!PhoneHost.watchReady()){
            new AlertDialog.Builder(this).setTitle("Turn on watch receiving")
                .setMessage("Enable Bluetooth or use the same private Wi-Fi. Tap Receive watch data, then return to Sleep to enable Follow watch.")
                .setPositiveButton("Open Watch",(d,v)->PhoneHost.openWatch(this))
                .setNegativeButton("Cancel",null).show();
            return;
        }
        if(!SoundModel.available(this)){offerModel();return;}
        if(lowBattery())return;
        new AlertDialog.Builder(this).setTitle("Follow watch sleep?")
            .setMessage("With watch 2.8.5 or later, this phone will use the microphone when your paired watch starts sleep tracking, even while locked. Only sound scores are saved.\n\nThe mic stops when the watch stops or after six minutes without a signal. A notification stays on while waiting. Only enable if everyone nearby agrees.")
            .setPositiveButton("Enable",(d,v)->enableFollowing(true))
            .setNegativeButton("Cancel",null).show();
    }
    private void enableFollowing(boolean ask){
        if(!PhoneHost.watchReady()||Listen.running||Listen.following())return;
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED||
                (api>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)){
            if(ask)requestPermissions(api>=33?new String[]{Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS}:
                new String[]{Manifest.permission.RECORD_AUDIO},51);
            else Toast.makeText(this,"Allow microphone and notifications to follow your watch",Toast.LENGTH_LONG).show();
            return;
        }
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){
            Toast.makeText(this,"Turn on BodyReadout notifications to follow your watch",Toast.LENGTH_LONG).show();
            return;
        }
        try{startForegroundService(new Intent(this,Listen.class).setAction("follow"));}
        catch(RuntimeException e){Toast.makeText(this,"Open Sleep and try again",Toast.LENGTH_LONG).show();}
    }
    void tap(){
        if(Listen.running||Listen.following()){startService(new Intent(this,Listen.class).setAction("stop"));return;}
        if(!SoundModel.available(this)){offerModel();return;}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(Build.VERSION.SDK_INT>=33?new String[]{Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS}:new String[]{Manifest.permission.RECORD_AUDIO},5);
        }else {

            if(Push.out(this).getUsableSpace()<20000000){Toast.makeText(this,"Check phone storage",Toast.LENGTH_LONG).show();return;}
            ListenPolicy selected=audio;
            if(selected.mode==0){launch(selected);return;}
            if(lowBattery())return;
            int chosen=selected.mode,days=selected.days;
            new AlertDialog.Builder(this).setTitle(chosen==1?"Save snoring clips?":"Record the full night?")
                .setMessage((chosen==1?"Clips include surrounding sounds and possible false matches.":(PhoneHost.LOCAL?"Full audio uses about 920 MB in 8 hours.":"All available audio will be sent, about 920 MB in 8 hours."))
                    +" This may capture private conversations. Only start if everyone present agrees. Audio is encrypted on "+(PhoneHost.LOCAL?"this phone":"your paired Mac")+" for "
                    +days+(days==1?" day.":" days.")+(PhoneHost.LOCAL?" Confirm each time you start.":" Keep the Mac awake on home Wi-Fi. Your choices are saved. Confirm each time you start."))
                .setNegativeButton("Cancel",null).setPositiveButton("Everyone agrees · Start",(d,v)->launch(selected)).show();
        }
    }
    @android.annotation.TargetApi(34)
    private void breathAccess(){
        if(!OxygenJob.ready(this)){Toast.makeText(this,"Turn on automatic sync in Settings first",Toast.LENGTH_LONG).show();return;}
        boolean active=Extras.active(this,2);
        new AlertDialog.Builder(this).setTitle("Breathing rate")
          .setMessage((PhoneHost.LOCAL?"Import Samsung respiratory rate from Health Connect on this phone. The watch may show only a nightly average.":"Read only Samsung respiratory rate from Health Connect and sync available times and breaths per minute to your Mac with oxygen. The watch may show only a nightly average."))
          .setNegativeButton("Cancel",null)
          .setPositiveButton(active?"Stop sync":"Import + auto sync",(dialog,v)->{
            OxygenJob.prefs(this).edit().putBoolean("respiration",!active).remove("rrState").apply();
            if(!active&&!OxygenJob.allowed(this,Extras.permission(2)))requestPermissions(new String[]{Extras.permission(2)},23);
            else if(!active)OxygenJob.request(this);
          }).show();
    }
    @android.annotation.TargetApi(34)
    private void extras(){
        if(!OxygenJob.ready(this)){Toast.makeText(this,"Turn on automatic sync in Settings first",Toast.LENGTH_LONG).show();return;}
        boolean[] chosen=new boolean[Extras.size()];
        for(int i=0;i<chosen.length;i++)chosen[i]=Extras.active(this,i);
        new AlertDialog.Builder(this).setTitle((PhoneHost.LOCAL?"Also import on this phone?":"Also sync to your Mac?")).setMultiChoiceItems(
            java.util.Arrays.copyOf(Extras.names,chosen.length),chosen,(d,i,on)->chosen[i]=on)
            .setPositiveButton("Apply",(d,v)->{
                java.util.List<String> ask=new java.util.ArrayList<>();
                SharedPreferences.Editor prefs=OxygenJob.prefs(this).edit();
                for(int i=0;i<chosen.length;i++){
                    prefs.putBoolean(Extras.types[i],chosen[i]);
                    if(chosen[i]&&!OxygenJob.allowed(this,Extras.permission(i)))ask.add(Extras.permission(i));
                }
                prefs.apply();
                if(!ask.isEmpty())requestPermissions(ask.toArray(new String[0]),23);else OxygenJob.request(this);
            }).setNegativeButton("Cancel",null).show();
    }
    private void toggleSync(){
        if(OxygenJob.enabled(this)){
            new AlertDialog.Builder(this).setTitle("Turn off automatic sync?")
                .setMessage((PhoneHost.LOCAL?"Stop scheduled imports and clear import choices? Saved records stay on this phone.":"This stops scheduled imports for all readings and clears your import choices. Saved data stays on your Mac."))
                .setPositiveButton("Turn off",(d,v)->{OxygenJob.disable(this);refresh();}).setNegativeButton("Cancel",null).show();return;
        }
        new AlertDialog.Builder(this).setTitle("Sync oxygen automatically?")
            .setMessage((PhoneHost.LOCAL?"Read Samsung Health oxygen from Health Connect and store timestamps and percentages locally. Check recent nights for late updates, even with the app closed. This never starts the microphone.":"Read only Samsung Health oxygen from Health Connect. Send timestamps and percentages to your paired Mac over Wi-Fi, starting with the last completed night. Recheck up to three recent nights for late data, even with the app closed. This never starts the microphone. You can turn sync off here."))
            .setPositiveButton("Enable",(d,w)->permissionStep()).setNegativeButton("Cancel",null).show();
    }
    private void permissionStep(){
        if(!OxygenJob.allowed(this,OxygenReader.READ)){
            requestPermissions(new String[]{OxygenReader.READ},21);return;
        }
        if(!OxygenJob.allowed(this,OxygenReader.BACKGROUND)){
            requestPermissions(new String[]{OxygenReader.BACKGROUND},22);return;
        }
        if(!OxygenJob.enable(this))explain();
        refresh();
    }
    private void explain(){
        new AlertDialog.Builder(this).setTitle("Automatic sync is off")
            .setMessage("Allow oxygen saturation and background reading for BodyReadout in Health Connect. If background access is unavailable, you can still use Preview.")
            .setPositiveButton("Close",null).show();
    }
    public void onRequestPermissionsResult(int n,String[] p,int[] g){
        super.onRequestPermissionsResult(n,p,g);
        if(n==AskVoice.PERMISSION){finder.voicePermission(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED);return;}
        if(n==23){OxygenJob.request(this);return;}
        if(n==21||n==22){
            if(g.length>0&&g[0]==0)h.post(this::permissionStep);else explain();
            return;
        }
        if(n==51){enableFollowing(false);return;}
        if(n==5 && g.length>0 && g[0]==0)tap();
        else Listen.message="Allow microphone to start";
    }
    Runnable tick=new Runnable(){public void run(){if(paired||current==0)refresh();h.postDelayed(this,800);}};
    public void onResume(){super.onResume();if(PhoneHost.redirect(this))return;finder.check();HomeDevices.check(this);Latest.refresh(this);UsageJob.now(this);WorkoutRelay.refresh(this);audio=ListenPolicy.load(getSharedPreferences("controls",0));h.post(tick);refresh();if(auto!=null && !Listen.running && OxygenJob.ready(this))OxygenJob.request(this);}
    @Override protected void onStop(){finder.stop();super.onStop();}
    public void onPause(){finder.pause();h.removeCallbacks(tick);finishDiscard();super.onPause();}
}
