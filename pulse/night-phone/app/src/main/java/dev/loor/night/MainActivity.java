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
    private int tight;
    private TextView desc,remote,action,connection,healthHint,previewDetail,session;
    private TextView clockLabel,delivery,deliver,pair;
    private dev.loor.brand.Digits clock;
    private LinearLayout connect,questions;
    private Reading sugarNow,pressureNow,weightNow;
    private NightUi.Row whose,timing;
    private NightUi.Row meter,cuff,scale,usage,replay,expiry,watchRow,series,skin,breathing,auto,extrasRow,share;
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
                    runOnUiThread(()->Toast.makeText(this,"Model verified. Tap Start when ready.",Toast.LENGTH_LONG).show());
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
            badge.setColorFilter(color);badge.setBackground(u.round(on?TINT:0,24));
            ((TextView)tabs[i].getChildAt(1)).setTextColor(color);
        }
        visible(footer,n==1);refresh();
    }
    private LinearLayout screen(int n){
        ScrollView scroll=new ScrollView(this);screens[n]=scroll;
        scroll.setVerticalScrollBarEnabled(false);scroll.setFillViewport(true);
        LinearLayout body=u.stack(false);scroll.addView(body);
        pages.addView(scroll,u.size(-1,-1));return body;
    }
    private LinearLayout inset(LinearLayout parent){
        var v=u.stack(false);v.setPadding(u.dp(20),0,u.dp(20),u.dp(15));parent.addView(v,u.full(0));return v;
    }
    private TextView centered(LinearLayout l,String name,int sp,int color,boolean bold,int top){
        TextView t=u.text(name,sp,color,bold);t.setGravity(Gravity.CENTER);l.addView(t,u.full(top));return t;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);u=new NightUi(this);
        paired=getSharedPreferences("mac",0).contains("token");
        audio=ListenPolicy.load(getSharedPreferences("controls",0));
        if(paired){Push.sync(this);CuffService.restore(this);}
        MeterService.restore(this);
        ScaleService.restore(this);
        // Readings are on this screen, so keep it out of screenshots and the recent apps list.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root=u.stack(false);u.insets(root);
        LinearLayout header=u.stack(true);u.pad(header,20,10);
        header.addView(logo());
        TextView title=u.text("BodyReadout",20,INK,true);title.setLetterSpacing(-.02f);
        var word=u.size(0,-2);word.weight=1;word.leftMargin=u.dp(10);header.addView(title,word);
        connection=u.text("",NightUi.SMALL,SOFT,true);connection.setCompoundDrawablePadding(u.dp(6));
        connection.setCompoundDrawables(u.icon(R.drawable.ic_laptop,SOFT,20),null,null,null);
        header.addView(connection);root.addView(header,u.full(0));
        pages=u.stack(false);root.addView(pages,new LinearLayout.LayoutParams(-1,0,1));
        footer=u.stack(false);footer.setPadding(u.dp(20),u.dp(6),u.dp(20),u.dp(14));root.addView(footer,u.full(0));
        today(inset(screen(0)));tonight(inset(screen(1)));settings(inset(screen(2)));
        View line=new View(this);line.setBackgroundColor(LINE);root.addView(line,u.size(-1,1));
        nav=u.stack(true);nav.setBackgroundColor(CARD);u.pad(nav,5,4);
        for(int i=0;i<3;i++){
            final int index=i;var tab=u.stack(false);tabs[i]=tab;tab.setGravity(Gravity.CENTER);u.pad(tab,0,4);
            ImageView glyph=u.image(icons[i],SOFT,24);u.pad(glyph,17,5);tab.addView(glyph,u.size(u.dp(58),u.dp(33)));
            centered(tab,titles[i],14,SOFT,true,4);
            u.ripple(tab,0,14);tab.setFocusable(true);tab.setOnClickListener(v->{if(current==index)screens[index].smoothScrollTo(0,0);else page(index);});
            nav.addView(tab,new LinearLayout.LayoutParams(0,-2,1));
        }
        root.addView(nav,u.full(0));setContentView(root);page(b==null?0:b.getInt("tab",0));
        if(api>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,()->{if(current!=0)page(0);else finish();});
    }
    // Only pre-33 Android dispatches this fallback. Newer devices use the callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){if(current!=0)page(0);else super.onBackPressed();}
    @Override public void onSaveInstanceState(Bundle out){
        out.putInt("tab",current);super.onSaveInstanceState(out);
    }
    private ImageView logo(){
        var v=new ImageView(this);v.setImageResource(R.drawable.logo);v.setLayoutParams(u.size(u.dp(32),u.dp(32)));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return v;
    }
    /** One line of the display: what it is and when, then the number. */
    private final class Reading {
        final String name;final TextView when,unit;final dev.loor.brand.Digits digits;final LinearLayout row;
        Reading(LinearLayout glass,String name,Class<?> screen){
            this.name=name;
            if(glass.getChildCount()>0){View line=new View(MainActivity.this);line.setBackgroundColor(GLASS_EDGE);glass.addView(line,u.size(-1,u.dp(1)));}
            row=u.stack(true);u.pad(row,16,14);row.setMinimumHeight(u.dp(84));
            var words=u.stack(false);words.addView(u.text(name,NightUi.BODY,GLASS_INK,true));
            when=u.text("",NightUi.SMALL,GLASS_INK,false);words.addView(when,u.full(4));
            row.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            var number=u.stack(false);number.setGravity(Gravity.END);
            digits=u.digits(46,SEGMENT);number.addView(digits,u.size(-2,-2));
            unit=u.text("",14,GLASS_INK,true);unit.setGravity(Gravity.END);number.addView(unit,u.full(5));
            var lp=u.size(-2,-2);lp.leftMargin=u.dp(10);row.addView(number,lp);
            u.ripple(row,0,2);row.setOnClickListener(v->startActivity(new Intent(MainActivity.this,screen)));glass.addView(row,u.full(0));
        }
        void show(Latest.Reading r,String empty,String units){
            digits.set(r==null?empty:r.value());
            u.set(when,r==null?"No reading here yet":Latest.when(MainActivity.this,r.at()));u.set(unit,units);
            row.setContentDescription(name+". "+(r==null?"No reading here yet":r.value().replace("/"," over ")+" "+units+". "+when.getText()));
        }
    }
    private void today(LinearLayout body){
        connect=u.stack(false);body.addView(connect,u.full(0));
        u.heading(connect,"Connect your Mac",true);
        u.note(connect,"Your readings stay on your own computer. The BodyReadout guide shows how to get the code.",8);
        scan=u.button("Scan the code on your Mac",false);
        scan.setOnClickListener(v->startActivityForResult(new Intent(this,PairScan.class),901));
        connect.addView(scan,u.full(16));
        pin=new EditText(this);pin.setHint("Then type the 8-digit code");pin.setHintTextColor(SOFT);pin.setSingleLine(true);
        pin.setInputType(18);pin.setTypeface(u.face(false));pin.setGravity(Gravity.CENTER);pin.setTextColor(INK);pin.setTextSize(NightUi.SECTION);
        pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8)});
        pin.setBackground(u.round(CARD,18));u.outline(pin,18);u.pad(pin,12,16);connect.addView(pin,u.full(12));
        pair=u.button("Connect",true);pair.setOnClickListener(v->pair());connect.addView(pair,u.full(12));

        u.heading(body,"Your latest readings",true);
        var glass=u.glass(body,14);
        sugarNow=new Reading(glass,"Blood sugar",SugarActivity.class);
        pressureNow=new Reading(glass,"Blood pressure",CuffActivity.class);
        weightNow=new Reading(glass,"Weight",ScaleActivity.class);
        delivery=u.note(body,"",12);
        deliver=u.button("Send to Mac now",false);
        deliver.setOnClickListener(v->{PressureSync.retry(this);Toast.makeText(this,"Trying again",Toast.LENGTH_SHORT).show();});
        body.addView(deliver,u.full(10));

        questions=u.group(body,18);
        whose=u.row(questions,R.drawable.ic_scale,WARN,"New weigh-in","Was this you?",
            v->startActivity(new Intent(this,ScaleActivity.class).putExtra("review",true)));
        timing=u.row(questions,R.drawable.ic_glucose,WARN,"Blood sugar test","Was it before or after food?",
            v->startActivity(new Intent(this,MeterActivity.class).putExtra("inbox",true)));

        var workout=u.button("Start workout",false);
        workout.setOnClickListener(v->startActivity(new Intent(this,DevicesActivity.class).putExtra("gym",true)));
        body.addView(workout,u.full(16));
        u.heading(body,"Add something",false);
        var meal=u.button("Log a meal",true);meal.setOnClickListener(v->startActivity(new Intent(this,MealActivity.class)));
        body.addView(meal,u.full(12));
        var type=u.button("Type a blood sugar",false);type.setOnClickListener(v->startActivity(new Intent(this,GlucoseActivity.class)));
        body.addView(type,u.full(10));
        var breathe=u.button("Check your breathing",false);breathe.setOnClickListener(v->{
            if(!paired){Toast.makeText(this,"Connect your Mac first",Toast.LENGTH_LONG).show();screens[0].smoothScrollTo(0,0);return;}
            if(Listen.running){Toast.makeText(this,"Stop listening first",Toast.LENGTH_LONG).show();return;}
            startActivity(new Intent(this,BreathActivity.class));
        });
        body.addView(breathe,u.full(10));
    }
    private void updateToday(){
        visible(connect,!paired);scan.setEnabled(!pairing);pair.setEnabled(!pairing);u.set(pair,pairing?"Connecting…":"Connect");
        sugarNow.show(Latest.get(this,"glucose"),"---","mg/dL");
        pressureNow.show(Latest.get(this,"pressure"),"---/--","mmHg");
        weightNow.show(Latest.weight(this),"---.-",Latest.pounds(this)?"lb":"kg");
        int n=PressureSync.waiting(this);
        u.set(delivery,(n==1?"1 entry is":n+" entries are")+" waiting for your Mac.");visible(delivery,n>0);
        delivery.setTextColor(n>0&&paired?WARN:SOFT);visible(deliver,n>0&&paired);
        boolean ask=ScaleStore.get(this).review()!=null;int open=MeterStore.get(this).missing();
        whose.show(ask);timing.show(open>0);visible(questions,ask||open>0);
        timing.state(open>1?open+" tests":"",WARN);
    }
    private void tonight(LinearLayout main){
        u.heading(main,"Sleep",true);
        var glass=u.glass(main,18);u.pad(glass,18,20);glass.setGravity(Gravity.CENTER_HORIZONTAL);
        // Beside a bed in the dark, light the digits rather than the whole panel.
        boolean dim=NightUi.dark();int lit=dim?GLASS:SEGMENT,words=dim?INK:GLASS_INK;
        if(dim)glass.setBackground(u.round(CARD,16));
        clock=u.digits(72,lit);glass.addView(clock,u.size(-2,-2));
        clockLabel=centered(glass,"",NightUi.BODY,words,true,14);
        desc=centered(glass,"",NightUi.SMALL,words,false,5);
        controls=u.group(main,18);
        watchRow=u.row(controls,R.drawable.ic_watch,ACCENT,"Record with my watch","",null);
        together=u.toggle();together.setContentDescription("Start and stop the watch with the phone");
        together.setChecked(getSharedPreferences("controls",0).getBoolean("together",false));
        watchRow.addView(together);u.ripple(watchRow,0,12);watchRow.setOnClickListener(v->together.toggle());
        together.setOnCheckedChangeListener((v,on)->{
            getSharedPreferences("controls",0).edit().putBoolean("together",on).apply();refresh();
        });
        replay=u.row(controls,R.drawable.ic_waves,ACCENT,"Keep sound","",v->u.choose("Keep sound on your Mac?",choices,hints,audio.mode,i->remember(i,audio.days)));
        expiry=u.row(controls,R.drawable.ic_clock,ACCENT,"Delete sound after","",v->u.choose("Delete sound after",new String[]{"1 day","7 days","30 days"},null,
            audio.days==1?0:audio.days==7?1:2,i->remember(audio.mode,new int[]{1,7,30}[i])));
        remote=u.note(main,"",14);
        session=u.note(main,"",12);
        // This page should sit still. Tighten it when it is a little too tall, and scroll only if that is not enough.
        View page=screens[1];page.setOverScrollMode(View.OVER_SCROLL_NEVER);
        page.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(main.getHeight()<=b-t||tight>0)return;
            tight=1;
            page.post(()->{
                u.pad(glass,18,12);clock.setLayoutParams(u.size(-2,u.dp(54)));
                for(View x:new View[]{glass,controls})((LinearLayout.LayoutParams)x.getLayoutParams()).topMargin=u.dp(12);
                for(var row:new NightUi.Row[]{watchRow,replay,expiry}){row.setMinimumHeight(u.dp(54));u.pad(row,16,8);}
                main.requestLayout();
            });
        });
        action=u.button("",true);action.setOnClickListener(v->{if(paired)tap();else page(0);});
        footer.addView(action,u.full(0));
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
    private void settings(LinearLayout body){
        u.heading(body,"Settings",true);
        macSettings=u.group(body,16);
        u.row(macSettings,R.drawable.ic_laptop,ACCENT,"Your Mac","",null);

        u.heading(body,"Your devices",false);
        var add=u.button("Connect new device",true);
        add.setOnClickListener(v->device(DevicesActivity.class,false));body.addView(add,u.full(12));
        var devices=u.group(body,12);
        cuff=u.row(devices,R.drawable.ic_health,ACCENT,"Blood pressure cuff","A&D UA-651BLE",v->device(CuffActivity.class,true));
        meter=u.row(devices,R.drawable.ic_glucose,ACCENT,"Blood sugar meter","Accu-Chek Guide",v->device(MeterActivity.class,false));
        scale=u.row(devices,R.drawable.ic_scale,ACCENT,"Scale","RENPHO ES-CS20M",v->device(ScaleActivity.class,false));
        u.row(devices,R.drawable.ic_breath,ACCENT,"CPAP machine","ResMed AirSense 11, experimental",v->device(AirActivity.class,false));

        u.heading(body,"From Samsung Health",false);
        healthHint=u.note(body,"",8);
        if(api>=34){
            var sync=u.group(body,12);
            auto=u.row(sync,R.drawable.ic_refresh,ACCENT,"Bring in new nights","",v->toggleSync());
            breathing=u.row(sync,R.drawable.ic_breath,ACCENT,"Breathing rate","",v->breathAccess());
            extrasRow=u.row(sync,R.drawable.ic_list,ACCENT,"Other readings","Sleep stages, heart rate variability and more",v->extras());
            share=u.row(sync,R.drawable.ic_shield,ACCENT,"What Samsung Health shares","Opens Health Connect permissions",v->sharing());
            previewDetail=u.row(sync,R.drawable.ic_oxygen,ACCENT,"Look at one night’s oxygen","",v->startActivity(new Intent(this,OxygenActivity.class))).detail;
            imports=u.stack(false);body.addView(imports,u.full(0));
            LinearLayout sdk=u.group(imports,12);
            series=u.row(sdk,R.drawable.ic_oxygen,ACCENT,"Detailed blood oxygen","",v->SamsungSeries.OXYGEN.choose(this));
            skin=u.row(sdk,R.drawable.ic_temperature,ACCENT,"Skin temperature","",v->SamsungSeries.SKIN.choose(this));
            retry=u.button("Check now",false);
            retry.setOnClickListener(v->{
                if(OxygenJob.ready(this)){
                    OxygenJob.prefs(this).edit().putString("state","Check requested · Waiting for Wi-Fi").apply();
                    OxygenJob.request(this);refresh();
                }else if(OxygenJob.enabled(this))permissionStep();else toggleSync();
            });
            body.addView(retry,u.full(14));
        }else healthHint.setText("Needs Android 14 or later.");

        u.heading(body,"Automatic help",false);
        var help=u.group(body,12);
        toggle(u.row(help,R.drawable.ic_watch,ACCENT,"Heart rate during workouts","Starts by itself when you work out at home.",null),
            "Automatic workout heart rate",WorkoutRelay.enabled(this),on->{
                getSharedPreferences("controls",0).edit().putBoolean("workoutRelay",on).apply();WorkoutRelay.refresh(this);
            });
        toggle(u.row(help,R.drawable.ic_clock,ACCENT,"Notice when I’m up","Using your phone in the morning ends the night.",null),
            "Use morning phone activity to help stop Night",MorningApp.enabled(this),on->MorningApp.enable(this,on));

        usage=u.row(help,R.drawable.ic_phone,ACCENT,"Phone use","How phone time lines up with your sleep",v->device(UsageActivity.class,true));

        u.heading(body,"Sound and privacy",false);
        u.note(body,"Saved sound is encrypted. Listening stops after 12 hours, or at 15% battery when unplugged.",10);
        u.note(body,"BodyReadout is not a medical device and cannot detect sleep apnea.",12);
        u.note(body,"Version "+BuildConfig.VERSION_NAME+" ("+BuildConfig.VERSION_CODE+")",20);
    }
    private String concise(String s){
        return s.replaceAll("(\\d{4})-(\\d{2})-(\\d{2}) · ", "$2/$3 · ").replace("Mac saved ","Saved ").replace(" · ","  ·  ");
    }
    private void updateHealth(boolean active){
        int missing=MeterStore.get(this).missing();
        meter.state(missing>0?"Needs you":!MeterService.state.isEmpty()?"On":MeterService.prefs(this).contains("address")?"Paused":"Set up",missing>0?WARN:ACCENT);
        boolean enabledCuff=PressureSync.prefs(this).getBoolean("enabled",false);
        cuff.state(!paired?"Set up":!CuffService.state.isEmpty()?(enabledCuff?"On":"Connecting"):PressureSync.prefs(this).contains("address")?"Paused":"Set up",ACCENT);
        cuff.lock(active);
        boolean review=ScaleStore.get(this).review()!=null;
        scale.state(review?"Review":!ScaleService.state.isEmpty()?"On":ScaleService.prefs(this).contains("address")?"Paused":"Set up",review?WARN:ACCENT);
        boolean sharing=UsageLog.enabled(this);
        usage.state(!sharing?"Off":UsageLog.allowed(this)?"On":"Needs you",sharing&&!UsageLog.allowed(this)?WARN:ACCENT);
        if(api<34)return;
        SharedPreferences sync=OxygenJob.prefs(this);
        boolean enabled=OxygenJob.enabled(this), ready=OxygenJob.ready(this);
        visible(imports,paired&&BuildConfig.HAS_SAMSUNG);breathing.show(paired);extrasRow.show(paired);auto.show(paired);visible(retry,paired);
        boolean oxygen=sync.getBoolean("samsungSeries",false),thermal=sync.getBoolean("samsungSkin",false);
        boolean breath=Extras.active(this,2);
        String state=OxygenJob.status(this);
        String[] checks=state.split("\n",2);
        boolean dated=checks[0].matches("^\\d{2}:\\d{2}.*");
        u.set(healthHint,!paired?"Connect your Mac on the Today screen first.":active?"Stop listening to change these.":ready&&dated?"Last checked at "+checks[0].substring(0,5)+".":state);
        series.state(oxygen?(ready?"Auto":"Paused"):sync.contains("seriesState")?"Manual":"Set up",oxygen&&!ready?WARN:ACCENT);
        skin.state(thermal?(ready?"Auto":"Paused"):sync.contains("skinState")?"Manual":"Set up",thermal&&!ready?WARN:ACCENT);
        series.subtitle(concise(sync.getString("seriesState","Overnight intervals and ranges")));
        skin.subtitle(concise(sync.getString("skinState","Overnight intervals in °C")));
        boolean requested=sync.getBoolean("respiration",false);
        breathing.state(breath?"Auto":requested?"Paused":"Set up",!breath&&requested?WARN:ACCENT);
        breathing.subtitle(breath?sync.getString("rrState","Waiting for Health Connect"):requested?"Check permissions":"Breaths per minute while asleep");
        u.set(previewDetail,dated&&paired?checks[0].substring(5).replaceFirst("^[ ·]+","")+(checks.length==2?"\n"+checks[1]:""):"See the numbers before sending them");
        auto.state(enabled?(ready?"On":"Paused"):"Off",enabled&&!ready?WARN:ACCENT);
        auto.subtitle(enabled?"Checks recent nights over Wi-Fi":"Turn on to copy recent nights to your Mac");
        for(NightUi.Row row:new NightUi.Row[]{series,skin,breathing,auto,share,extrasRow})row.lock(active);
        boolean pending=state.startsWith("Check requested")&&ready;
        u.set(retry,!enabled?"Turn on":!ready?"Review permissions":pending?"Waiting for Wi-Fi…":"Check now");
        retry.setEnabled(!active&&!pending);retry.setAlpha(retry.isEnabled()?1:.75f);
    }
    private void refresh(){
        boolean active=Listen.running;
        int mode=active?Listen.audioMode:audio.mode;
        int days=active?Listen.retention:audio.days;
        visible(controls,paired);
        u.set(connection,paired?"Mac connected":"Not connected");
        visible(connection,getResources().getConfiguration().screenWidthDp>=330*getResources().getConfiguration().fontScale);
        ((NightUi.Row)macSettings.getChildAt(0)).subtitle(paired?"Connected":"Connect it on the Today screen");
        if(current==0){updateToday();return;}
        if(current==2){updateHealth(active);return;}
        replay.state(choices[mode],ACCENT);expiry.show(mode!=0);expiry.state(days+(days==1?" day":" days"),ACCENT);
        together.setEnabled(!active);watchRow.lock(active);replay.lock(active);expiry.lock(active);
        boolean watch=together.isChecked();
        boolean finishing=active&&Listen.finishing;
        boolean recent=Listen.good+Listen.missing>0;
        String headline="Ready for tonight",digits=android.text.format.DateFormat.format(
            android.text.format.DateFormat.is24HourFormat(this)?"H:mm":"h:mm",new java.util.Date()).toString();
        String detail="Plug your phone in by the bed.";
        if(!paired){headline="Not connected yet";detail="Connect your Mac to record a night.";}
        else if(active){
            long sec=Math.max(0,(SystemClock.elapsedRealtime()-Listen.since)/1000);
            digits=String.format(java.util.Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60);
            headline=finishing?"Finishing":"Listening";
            detail=Listen.message.equals("Listening")?"You can turn the screen off.":Listen.message;
        }else if(!Listen.message.equals("Ready to start")){
            if(recent){headline="Night finished";if(!Listen.message.equals("Listening stopped"))detail=Listen.message;}
            else if(!Listen.message.equals("Listening stopped"))headline=Listen.message;
        }
        clock.set(digits);clock.setContentDescription(digits);u.set(clockLabel,headline);u.set(desc,detail);
        String call=!paired?"Connect your Mac":finishing?"Finishing…":active?(watch?"Stop night":"Stop listening"):(watch?"Start night":"Start listening");
        if(!styled||red!=active||!android.text.TextUtils.equals(call,action.getContentDescription())){
            styled=true;red=active;
            u.ripple(action,active?STOP:ACCENT,30);action.setTextColor(active?ON_STOP:ON_ACCENT);
            android.text.SpannableString label=new android.text.SpannableString("   "+call);
            label.setSpan(new android.text.style.ImageSpan(u.icon(!paired?R.drawable.ic_link:active?R.drawable.ic_stop:R.drawable.ic_mic,active?ON_STOP:ON_ACCENT,22),android.text.style.ImageSpan.ALIGN_CENTER),0,1,0);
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
    void tap(){
        if(Listen.running){startService(new Intent(this,Listen.class).setAction("stop"));return;}
        if(!SoundModel.available(this)){
            new AlertDialog.Builder(this).setTitle("Add the sound classifier")
                .setMessage("Download Google’s YAMNet file once, then return here to select it. Sound analysis runs on your phone.")
                .setPositiveButton("Choose file",(d,i)->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),902))
                .setNeutralButton("Download",(d,i)->startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(
                    "https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite"))))
                .setNegativeButton("Cancel",null).show();return;
        }
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(Build.VERSION.SDK_INT>=33?new String[]{Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS}:new String[]{Manifest.permission.RECORD_AUDIO},5);
        }else {

            if(Push.out(this).getUsableSpace()<20000000){Toast.makeText(this,"Check phone storage",Toast.LENGTH_LONG).show();return;}
            ListenPolicy selected=audio;
            if(selected.mode==0){launch(selected);return;}
            if(lowBattery())return;
            int chosen=selected.mode,days=selected.days;
            new AlertDialog.Builder(this).setTitle(chosen==1?"Save snoring clips?":"Record the full night?")
                .setMessage((chosen==1?"Clips include surrounding sounds and possible false matches.":"All available audio will be sent, about 920 MB in 8 hours.")
                    +" This may capture private conversations. Only start if everyone present agrees. Audio is encrypted on your paired Mac for "
                    +days+(days==1?" day.":" days.")+" Keep the Mac awake on home Wi-Fi. Your choices are saved. Confirm each time you start.")
                .setNegativeButton("Cancel",null).setPositiveButton("Everyone agrees · Start",(d,v)->launch(selected)).show();
        }
    }
    @android.annotation.TargetApi(34)
    private void breathAccess(){
        if(!OxygenJob.ready(this)){Toast.makeText(this,"Turn on automatic sync in Settings first",Toast.LENGTH_LONG).show();return;}
        boolean active=Extras.active(this,2);
        new AlertDialog.Builder(this).setTitle("Breathing rate")
          .setMessage("Read only Samsung respiratory rate from Health Connect and sync available times and breaths per minute to your Mac with oxygen. The watch may show only a nightly average.")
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
        new AlertDialog.Builder(this).setTitle("Also sync to your Mac?").setMultiChoiceItems(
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
                .setMessage("This stops scheduled imports for all readings and clears your import choices. Saved data stays on your Mac.")
                .setPositiveButton("Turn off",(d,v)->{OxygenJob.disable(this);refresh();}).setNegativeButton("Cancel",null).show();return;
        }
        new AlertDialog.Builder(this).setTitle("Sync oxygen automatically?")
            .setMessage("Read only Samsung Health oxygen from Health Connect. Send timestamps and percentages to your paired Mac over Wi-Fi, starting with the last completed night. Recheck up to three recent nights for late data, even with the app closed. This never starts the microphone. You can turn sync off here.")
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
        if(n==23){OxygenJob.request(this);return;}
        if(n==21||n==22){
            if(g.length>0&&g[0]==0)h.post(this::permissionStep);else explain();
            return;
        }
        if(n==5 && g.length>0 && g[0]==0)tap();
        else Listen.message="Allow microphone to start";
    }
    Runnable tick=new Runnable(){public void run(){if(paired||current==0)refresh();h.postDelayed(this,800);}};
    public void onResume(){super.onResume();HomeDevices.check(this);Latest.refresh(this);UsageJob.now(this);WorkoutRelay.refresh(this);audio=ListenPolicy.load(getSharedPreferences("controls",0));h.post(tick);refresh();if(auto!=null && !Listen.running && OxygenJob.ready(this))OxygenJob.request(this);}
    public void onPause(){h.removeCallbacks(tick);super.onPause();}
}
