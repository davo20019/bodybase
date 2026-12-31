package dev.loor.night;

import android.app.*;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.text.DateFormat;
import java.util.*;
import static dev.loor.night.NightUi.*;

/** Manual entry, review, and delivery are three distinct states. */
public final class GlucoseActivity extends Activity {
    private NightUi u;
    private EditText number;
    private TextView date,time,nowChip,error,review,delivery,retry;
    private LinearLayout timingSlot;
    private int selectedTiming=Glucose.Timing.UNSURE.ordinal();
    private final Calendar stamp=Calendar.getInstance();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private boolean writing,editedTime;
    private String submitted;
    private ScrollView scroll;
    private final Runnable refresh=new Runnable(){
        public void run(){status();handler.postDelayed(this,1000);}
    };

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        u=new NightUi(this);
        LinearLayout root=u.stack(false);u.insets(root);
        u.topBar(root,"Log glucose",null,null);
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout body=u.stack(false);body.setPadding(u.dp(20),u.dp(8),u.dp(20),u.dp(8));
        scroll.addView(body);
        LinearLayout field=new LinearLayout(this);
        field.setOrientation(LinearLayout.HORIZONTAL);
        field.setBaselineAligned(true);
        u.pad(field,18,6);
        u.glass(body,0).addView(field,u.full(0));
        number=new EditText(this);number.setTextColor(SEGMENT);number.setTextSize(42);
        int mutedHint=(GLASS_INK&0xffffff)|(NightUi.dark()?0x66000000:0x55000000);
        number.setHint("---");number.setHintTextColor(mutedHint);number.setSingleLine(true);
        number.setBackground(null);number.setMinHeight(u.dp(54));number.setTypeface(u.face(true));
        number.setContentDescription("Blood sugar in milligrams per deciliter");
        number.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        // Numeric keyboard without a digits-only filter. Reject a pasted decimal
        // instead of silently stripping its separator and changing its value.
        number.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        number.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        number.setOnEditorActionListener((v,action,event)->{if(action!=EditorInfo.IME_ACTION_DONE)return false;hideKeyboard();return true;});
        field.addView(number,new LinearLayout.LayoutParams(0,-2,1));
        TextView unit=u.text("mg/dL",NightUi.BODY,GLASS_INK,true);
        var ulp=u.size(-2,-2);ulp.leftMargin=u.dp(10);
        field.addView(unit,ulp);
        field.setOnClickListener(v->{number.requestFocus();getSystemService(InputMethodManager.class).showSoftInput(number,0);});

        var whenRow=u.stack(true);
        var whenHeading=u.text("When was it taken?",SECTION,INK,true);
        whenHeading.setLetterSpacing(-.01f);whenHeading.setAccessibilityHeading(true);
        whenRow.addView(whenHeading,new LinearLayout.LayoutParams(0,-2,1));
        nowChip=u.text("Now",SMALL+1,ACCENT,true);
        nowChip.setGravity(Gravity.CENTER);nowChip.setMinHeight(u.dp(48));nowChip.setMinWidth(u.dp(64));
        u.pad(nowChip,16,8);u.rippleCard(nowChip,TINT,12,ACCENT,Math.max(1,u.dp(1)),ACCENT);
        u.asButton(nowChip);
        nowChip.setOnClickListener(v->{
            editedTime=false;stamp.setTimeInMillis(System.currentTimeMillis());displayTime();status();
        });
        whenRow.addView(nowChip,u.size(-2,-2));
        whenRow.setMinimumHeight(u.dp(48));body.addView(whenRow,u.full(4));

        LinearLayout picks=u.stack(true);body.addView(picks,u.full(0));
        date=u.button("",false);time=u.button("",false);
        var left=new LinearLayout.LayoutParams(0,-2,1.15f);left.rightMargin=u.dp(8);
        picks.addView(date,left);picks.addView(time,new LinearLayout.LayoutParams(0,-2,1));
        date.setOnClickListener(v->{
            hideKeyboard();
            new DatePickerDialog(this,(picker,y,m,day)->{
                stamp.set(y,m,day);editedTime=true;displayTime();
            },stamp.get(Calendar.YEAR),stamp.get(Calendar.MONTH),stamp.get(Calendar.DAY_OF_MONTH)).show();
        });
        time.setOnClickListener(v->{
            hideKeyboard();
            new TimePickerDialog(this,(picker,h,m)->{
                stamp.set(Calendar.HOUR_OF_DAY,h);stamp.set(Calendar.MINUTE,m);
                stamp.set(Calendar.SECOND,0);stamp.set(Calendar.MILLISECOND,0);
                editedTime=true;displayTime();
            },stamp.get(Calendar.HOUR_OF_DAY),stamp.get(Calendar.MINUTE),android.text.format.DateFormat.is24HourFormat(this)).show();
        });

        u.heading(body,"Before or after food?",false);
        timingSlot=u.stack(false);body.addView(timingSlot,u.full(8));

        delivery=u.live(body,10);
        retry=u.button(PhoneHost.LOCAL?"Try again":"Send to Mac now",false);
        retry.setOnClickListener(v->{PressureSync.retry(this);Toast.makeText(this,"Trying again",Toast.LENGTH_SHORT).show();});
        body.addView(retry,u.full(10));

        LinearLayout footer=u.footerDock(root);
        error=u.text("",14,WARN,true);error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        var elp=u.full(0);elp.bottomMargin=u.dp(8);footer.addView(error,elp);
        review=u.button("Save",true);review.setOnClickListener(v->submit());footer.addView(review,u.full(0));

        if(b!=null){
            stamp.setTimeInMillis(b.getLong("at"));editedTime=b.getBoolean("editedTime");
            number.setText(b.getString("value",""));
            int savedIdx=b.getInt("timing",selectedTiming);
            selectedTiming=savedIdx>=0&&savedIdx<Glucose.Timing.values().length?savedIdx:selectedTiming;
            submitted=b.getString("submitted");
        }
        if(b==null)submitted=GlucoseSync.prefs(this).getString("latest",null);
        buildTimings();
        number.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){
                error.setVisibility(View.GONE);
                if(!writing)status();
            }
        });
        displayTime();setContentView(root);
        // The number is why this screen is open, so start there.
        if(b==null){
            number.requestFocus();
            number.postDelayed(()->{
                if(hasWindowFocus()&&number.hasFocus())getSystemService(InputMethodManager.class).showSoftInput(number,InputMethodManager.SHOW_IMPLICIT);
            },250);
        }
    }
    private void buildTimings(){
        timingSlot.removeAllViews();
        var values=Glucose.Timing.values();
        String[] labels=new String[values.length];
        for(int i=0;i<values.length;i++)labels[i]=values[i].label;
        u.choicePills(timingSlot,0,labels,selectedTiming,idx->{
            selectedTiming=idx;hideKeyboard();error.setVisibility(View.GONE);status();
        });
    }
    private void displayTime(){
        u.set(date,DateFormat.getDateInstance(DateFormat.MEDIUM).format(stamp.getTime()));
        u.set(time,android.text.format.DateFormat.getTimeFormat(this).format(stamp.getTime()));
        nowChip.setVisibility(editedTime?View.VISIBLE:View.GONE);
    }
    private void hideKeyboard(){
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(number.getWindowToken(),0);
        number.clearFocus();
    }
    private void fail(String reason){error.setText(reason);error.setVisibility(View.VISIBLE);}
    private void submit(){
        if(writing)return;
        hideKeyboard();
        String input=number.getText().toString().trim();
        if(input.isEmpty()){fail("Enter your reading in mg/dL.");return;}
        try{Glucose.parse(input);}
        catch(IllegalArgumentException e){fail("Use a whole number from 10 to 600 mg/dL.");return;}
        if(!editedTime){stamp.setTimeInMillis(System.currentTimeMillis());displayTime();}
        if(stamp.getTimeInMillis()<=0){fail("Choose a date after January 1, 1970.");return;}
        if(PhoneHost.LOCAL&&(stamp.getTimeInMillis()<1500000000000L||stamp.getTimeInMillis()>4000000000000L)){
            fail("Choose a date after July 2017.");return;
        }
        final Glucose reading=new Glucose(stamp.getTimeInMillis(),input,Glucose.Timing.values()[selectedTiming]);
        error.setVisibility(View.GONE);
        // Ordinary readings save at once. Unusual ones get a second look, in case of a typo.
        if(reading.value>=55&&reading.value<=300){save(reading);return;}
        String when=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(reading.at));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Is "+reading.value+" mg/dL right?")
            .setMessage(reading.timing.label+"\n"+when)
            .setNegativeButton("Edit",null).setPositiveButton("Save",(d,i)->save(reading)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void save(Glucose reading){
        if(writing)return;
        writing=true;review.setEnabled(false);u.set(review,"Saving…");
        GlucoseSync.enqueue(this,reading,id->{
            if(isFinishing()||isDestroyed())return;
            writing=false;review.setEnabled(true);u.set(review,"Save");
            if(id==null){fail("Could not save on this phone. Check storage and try again.");return;}
            submitted=id;number.setText("");
            startActivity(new android.content.Intent(this,SugarActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP|android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
        });
    }
    private void status(){
        if(writing)return;
        if(!editedTime){stamp.setTimeInMillis(System.currentTimeMillis());displayTime();}
        int n=GlucoseSync.pending(this).length;
        boolean paired=getSharedPreferences("mac",0).contains("token");
        boolean drafting=number.length()>0||editedTime;
        boolean saved=!drafting&&GlucoseSync.confirmed(this,submitted);
        String note=saved?"Last reading · Saved on Mac":"";
        if(n>0)note=n+" waiting for your Mac"+(paired?"":" · Connect it on Today");
        if(PhoneHost.LOCAL){
            if(saved)note="Last reading · Saved on phone";
            else if(n>0)note=n+" not in your history yet";
        }
        u.set(delivery,note);delivery.setTextColor(saved?INK:n>0?WARN:SOFT);
        retry.setVisibility(n>0&&(PhoneHost.LOCAL||paired)?View.VISIBLE:View.GONE);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        out.putLong("at",stamp.getTimeInMillis());out.putBoolean("editedTime",editedTime);
        out.putString("value",number.getText().toString());out.putInt("timing",selectedTiming);
        out.putString("submitted",submitted);super.onSaveInstanceState(out);
    }
    @Override protected void onResume(){super.onResume();handler.post(refresh);PressureSync.retry(this);}
    @Override protected void onPause(){handler.removeCallbacks(refresh);super.onPause();}
}
