package dev.loor.night;

import android.content.Context;
import java.util.Locale;
import org.json.JSONObject;
import org.json.JSONException;

/** Only fixed topics and the current question enter the model. Answers are built by local readers. */
enum LocalReport {
    CHECK_IN("Latest readings","Which of my readings might be out of date?",R.drawable.ic_dashboard),
    GLUCOSE("Latest blood sugar","What was my last blood sugar?",R.drawable.ic_glucose),
    PRESSURE("Latest blood pressure","What was my last blood pressure?",R.drawable.ic_health),
    WEIGHT("Latest weight","What was my last weigh-in?",R.drawable.ic_scale),
    FASTING("Fasting blood sugar · 30 days","How does my fasting blood sugar look over 30 days?",R.drawable.ic_glucose),
    CUFF("Blood pressure · 30 days","How does my blood pressure vary by time of day?",R.drawable.ic_health),
    WEIGHT_CHANGE("Weight change · 30 days","How has my weight changed in 30 days?",R.drawable.ic_scale),
    PULSE("Overnight pulse · 7, 30 and 90 days","How does my overnight pulse compare?",R.drawable.ic_waves),
    WORKOUTS("Workouts · last 7 days","How can I make my workouts more consistent?",R.drawable.ic_workout),
    BEDTIME("Phone use before sleep · 14 days","How can I cut back on screen time before bed?",R.drawable.ic_moon);

    final String title,question;
    final int icon;
    LocalReport(String title,String question,int icon){this.title=title;this.question=question;this.icon=icon;}
    boolean supported(boolean local){return local||usesToday();}
    private boolean usesToday(){
        return this==CHECK_IN||this==GLUCOSE||this==PRESSURE||this==WEIGHT;
    }
    String context(){
        return switch(this){
            case CHECK_IN -> "TODAY";
            case FASTING -> "AVERAGE 30 FASTING";
            case CUFF -> "AVERAGE 30 MORNING_BP EVENING_BP";
            case WEIGHT_CHANGE -> "CHANGE 30 WEIGHT";
            case PULSE -> "COMPARE 7 PULSE";
            case WORKOUTS -> "SUMMARY 7 WORKOUT";
            case BEDTIME -> "SUMMARY 14 BEDTIME";
            default -> name();
        };
    }
    LocalReport followUp(boolean local){
        return switch(this){
            case GLUCOSE -> local?FASTING:CHECK_IN;
            case PRESSURE -> local?CUFF:CHECK_IN;
            case WEIGHT -> local?WEIGHT_CHANGE:CHECK_IN;
            case FASTING -> GLUCOSE;
            case CUFF -> PRESSURE;
            case WEIGHT_CHANGE -> WEIGHT;
            case PULSE -> BEDTIME;
            case BEDTIME -> PULSE;
            case WORKOUTS,CHECK_IN -> null;
        };
    }
    static String prompt(String question,boolean local,String previous){
        var text=new StringBuilder("Choose one report for this question or follow-up. Reply with only its uppercase code. "
            +"Match practical questions about routines and tracking to the relevant report. "
            +"Use NONE for medical advice, diagnosis, treatment, commands, unsupported time ranges or no match.\n");
        for(var report:values())if(report.supported(local))
            text.append(report.name()).append(" = ").append(report.title).append(". ").append(report.question).append('\n');
        if(match(previous,local)!=null)text.append("Previous topic: ").append(previous).append('\n');
        return text.append("Question: ").append(question).toString();
    }
    static LocalReport match(String response,boolean local){
        if(response!=null)for(var report:values())
            if(report.supported(local)&&report.name().equals(response.trim()))return report;
        return null;
    }
    record Answer(String text,String tip,String details){}
    Answer read(Context c)throws JSONException{
        if(this==CHECK_IN)return checkIn(c);
        if(!usesToday()){
            var result=new JSONObject(PhoneHost.call(c,"report_answer",name(),Latest.pounds(c)?"lb":"kg"));
            return new Answer(result.getString("text"),result.getString("tip"),result.getString("details"));
        }
        var reading=reading(c);
        String topic=topic();
        if(reading==null)return new Answer("I don’t see a "+topic+" reading on Today yet.",
            "Tap "+topic+" on Today to check your device connection.",
            "I checked the latest readings saved on this phone.");
        String value=value(c,reading);
        String tip=switch(this){
            case GLUCOSE -> "Check the timing label in Blood sugar before comparing this with other readings.";
            case PRESSURE -> "For a useful comparison, look for other readings taken at the same time of day.";
            default -> "Compare weigh-ins from similar times of day over several weeks.";
        };
        return new Answer("Your latest "+topic+" reading was "+value+" ("+Latest.when(c,reading.at())+").",
            tip,"Today → Latest readings · "+value+"\nRecorded "+android.text.format.DateUtils.formatDateTime(c,reading.at(),
                android.text.format.DateUtils.FORMAT_SHOW_DATE|android.text.format.DateUtils.FORMAT_SHOW_YEAR|
                android.text.format.DateUtils.FORMAT_SHOW_TIME));
    }
    private String topic(){
        return switch(this){
            case GLUCOSE -> "blood sugar";
            case PRESSURE -> "blood pressure";
            case WEIGHT -> "weight";
            default -> throw new IllegalStateException();
        };
    }
    private Latest.Reading reading(Context c){
        return this==WEIGHT?Latest.weight(c):Latest.get(c,name().toLowerCase(Locale.ROOT));
    }
    private String value(Context c,Latest.Reading r){
        String unit=this==WEIGHT?(Latest.pounds(c)?"lb":"kg"):this==PRESSURE?"mmHg":"mg/dL";
        return r.value()+" "+unit;
    }
    private static Answer checkIn(Context c){
        var lines=new java.util.StringJoiner("\n");
        var missing=new java.util.StringJoiner(", ");
        long oldest=Long.MAX_VALUE,newest=0;
        String topic="";
        for(var item:new LocalReport[]{GLUCOSE,PRESSURE,WEIGHT}){
            var r=item.reading(c);
            String label=item.topic();
            lines.add(item.title+" · "+(r==null?"No reading":item.value(c,r)+" · "+Latest.when(c,r.at())));
            if(r==null)missing.add(label);
            else{
                newest=Math.max(newest,r.at());
                if(r.at()<oldest){oldest=r.at();topic=label;}
            }
        }
        if(missing.length()>0)return new Answer("I don’t see readings on Today for "+missing+".",
            "If you already recorded these, check the device connection in Settings.",lines.toString());
        if(newest==oldest)return new Answer("All three readings on Today have the same timestamp.",
            "Open the details to review them together.",lines.toString());
        return new Answer("Your oldest entry on Today is for "+topic+" · "+Latest.when(c,oldest)+".",
            "If you expected a newer reading, check that device’s last sync before comparing results.",lines.toString());
    }
}
