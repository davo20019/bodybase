package dev.loor.night;

import android.app.*;
import android.graphics.Typeface;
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
    private TextView date,time,error,review,delivery,retry;
    private RadioGroup timings;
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
        scroll=new ScrollView(this);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout body=u.stack(false);body.setPadding(u.dp(20),u.dp(5),u.dp(20),u.dp(16));
        scroll.addView(body);
        TextView back=u.text("‹   Health data",16,MINT,true);
        back.setMinHeight(u.dp(48));back.setGravity(Gravity.CENTER_VERTICAL);
        back.setOnClickListener(v->finish());body.addView(back,u.full(0));
        u.heading(body,"Blood sugar",true);
        u.note(body,"Enter a whole number from 10 to 600.",6);
        LinearLayout field=u.stack(true);field.setBackground(u.round(CARD,18));u.pad(field,18,8);
        body.addView(field,u.full(17));
        number=new EditText(this);number.setTextColor(INK);number.setTextSize(32);
        number.setHint("Reading");number.setHintTextColor(SOFT);number.setSingleLine(true);
        number.setBackground(null);number.setMinHeight(u.dp(54));number.setTypeface(Typeface.DEFAULT_BOLD);
        number.setContentDescription("Blood sugar in milligrams per deciliter");
        number.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        // Numeric keyboard without a digits-only filter. Reject a pasted decimal
        // instead of silently stripping its separator and changing its value.
        number.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        number.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        number.setOnEditorActionListener((v,action,event)->{if(action!=EditorInfo.IME_ACTION_DONE)return false;hideKeyboard();return true;});
        field.addView(number,new LinearLayout.LayoutParams(0,-2,1));
        field.addView(u.text("mg/dL",17,SUN,true));
        field.setOnClickListener(v->{number.requestFocus();getSystemService(InputMethodManager.class).showSoftInput(number,0);});

        u.heading(body,"When was it taken?",false);
        LinearLayout picks=u.stack(true);body.addView(picks,u.full(10));
        date=u.button("",0,false);time=u.button("",0,false);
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

        u.heading(body,"Timing",false);
        timings=new RadioGroup(this);timings.setOrientation(LinearLayout.VERTICAL);
        timings.setBackground(u.round(CARD,18));timings.setClipToOutline(true);
        body.addView(timings,u.full(10));
        for(Glucose.Timing t:Glucose.Timing.values()){
            RadioButton option=new RadioButton(this);
            option.setId(t.ordinal()+1);option.setText(t.label);option.setTextSize(16);option.setTextColor(INK);
            option.setMinimumHeight(u.dp(48));u.pad(option,14,6);u.ripple(option,0,10);
            timings.addView(option,new RadioGroup.LayoutParams(-1,-2));
        }
        timings.setOnCheckedChangeListener((group,id)->{hideKeyboard();error.setVisibility(View.GONE);if(id!=View.NO_ID)status();});
        delivery=u.note(body,"",16);delivery.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        retry=u.button("Retry Mac sync",R.drawable.ic_refresh,false);
        retry.setOnClickListener(v->{PressureSync.retry(this);Toast.makeText(this,"Retry requested",Toast.LENGTH_SHORT).show();});
        body.addView(retry,u.full(10));
        LinearLayout footer=u.stack(false);u.pad(footer,20,12);root.addView(footer,u.full(0));
        error=u.text("",14,SUN,true);error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        footer.addView(error,u.full(0));
        review=u.button("Review reading",0,true);review.setOnClickListener(v->confirm());footer.addView(review,u.full(6));
        if(b!=null){
            stamp.setTimeInMillis(b.getLong("at"));editedTime=b.getBoolean("editedTime");
            number.setText(b.getString("value",""));timings.check(b.getInt("timing",-1));
            submitted=b.getString("submitted");
        }
        if(b==null)submitted=GlucoseSync.prefs(this).getString("latest",null);
        number.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){
                error.setVisibility(View.GONE);
                if(!writing)status();
            }
        });
        displayTime();setContentView(root);
    }
    private void displayTime(){
        u.set(date,DateFormat.getDateInstance(DateFormat.MEDIUM).format(stamp.getTime()));
        u.set(time,android.text.format.DateFormat.getTimeFormat(this).format(stamp.getTime()));
    }
    private void hideKeyboard(){
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(number.getWindowToken(),0);
        number.clearFocus();
    }
    private void fail(String reason){error.setText(reason);error.setVisibility(View.VISIBLE);}
    private void confirm(){
        if(writing)return;
        hideKeyboard();
        String input=number.getText().toString().trim();
        int id=timings.getCheckedRadioButtonId();
        if(input.isEmpty()){fail("Enter your reading in mg/dL.");return;}
        try{Glucose.parse(input);}
        catch(IllegalArgumentException e){fail("Use a whole number from 10 to 600 mg/dL.");return;}
        if(id==View.NO_ID){fail("Choose a timing option, including Not sure if needed.");return;}
        if(!editedTime){stamp.setTimeInMillis(System.currentTimeMillis());displayTime();}
        if(stamp.getTimeInMillis()<=0){fail("Choose a date after January 1, 1970.");return;}
        final Glucose reading=new Glucose(stamp.getTimeInMillis(),input,Glucose.Timing.values()[id-1]);
        error.setVisibility(View.GONE);
        String when=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(reading.at));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Confirm blood sugar")
            .setMessage(reading.value+" mg/dL\n"+reading.timing.label+"\n"+when)
            .setNegativeButton("Edit",null).setPositiveButton("Save reading",(d,i)->save(reading)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void save(Glucose reading){
        if(writing)return;
        writing=true;review.setEnabled(false);u.set(review,"Saving on phone…");
        u.set(delivery,"Saving on phone…");
        GlucoseSync.enqueue(this,reading,id->{
            if(isFinishing()||isDestroyed())return;
            writing=false;review.setEnabled(true);u.set(review,"Review reading");
            if(id==null){fail("Could not save on this phone. Check storage and try again.");return;}
            submitted=id;number.setText("");timings.clearCheck();editedTime=false;
            stamp.setTimeInMillis(System.currentTimeMillis());displayTime();
            status();
            scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
        });
    }
    private void status(){
        if(writing)return;
        if(!editedTime){stamp.setTimeInMillis(System.currentTimeMillis());displayTime();}
        int n=GlucoseSync.pending(this).length;
        boolean paired=getSharedPreferences("mac",0).contains("token");
        boolean drafting=number.length()>0||timings.getCheckedRadioButtonId()!=View.NO_ID||editedTime;
        boolean saved=!drafting&&GlucoseSync.confirmed(this,submitted);
        String note=saved?"Last reading · Saved on Mac":n>0&&!drafting?"Saved on phone · Waiting for Mac":"Review your reading before saving.";
        if(n>0)note+="\n"+n+" pending"+(paired?" · Retries over Wi-Fi":" · Pair your Mac on Tonight");
        u.set(delivery,note);delivery.setTextColor(saved?MINT:n>0?SUN:SOFT);
        retry.setVisibility(n>0&&paired?View.VISIBLE:View.GONE);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        out.putLong("at",stamp.getTimeInMillis());out.putBoolean("editedTime",editedTime);
        out.putString("value",number.getText().toString());out.putInt("timing",timings.getCheckedRadioButtonId());
        out.putString("submitted",submitted);super.onSaveInstanceState(out);
    }
    @Override protected void onResume(){super.onResume();handler.post(refresh);PressureSync.retry(this);}
    @Override protected void onPause(){handler.removeCallbacks(refresh);super.onPause();}
}
