package dev.loor.pulse;

import android.app.*;
import android.os.*;
import android.widget.Toast;
import android.view.WindowManager;
import java.util.Date;

public final class DayPulseSettings extends Activity {
    private Look.Menu menu;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable tick=()->draw(true);
    private String shown;
    private boolean details;
    @Override public void onBackPressed(){
        if(details){details=false;draw(false);}else super.onBackPressed();
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        menu=new Look.Menu(this);setContentView(menu.scroll);
    }
    @Override public void onResume(){super.onResume();draw(false);}
    @Override public void onPause(){main.removeCallbacks(tick);super.onPause();}
    private String time(long stamp){
        return android.text.format.DateFormat.getTimeFormat(this).format(new Date(stamp));
    }
    private void choose(String cert,boolean history){
        if(!Look.toPhone(this)||cert.isEmpty()||!cert.equals(getSharedPreferences("mac",0).getString("cert",""))){
            draw(false);return;
        }
        DayPulseService.prefs(this).edit().putString("receiver",cert)
            .putLong("shareAfter",history?0:System.currentTimeMillis()).remove("sent").apply();
        if(history&&DayPulseService.active!=null)DayPulseService.active.sync();
        draw(false);
    }
    private void draw(boolean preserve){
        main.removeCallbacks(tick);main.postDelayed(tick,2000);
        var p=DayPulseService.prefs(this);
        boolean enabled=DayPulseService.enabled(this);
        var service=DayPulseService.active;
        long at=p.getLong("sample",0),sent=p.getLong("sent",0);
        String status=!enabled?"Off":service==null?"Paused":p.getString("state","Starting");
        boolean phone=Look.toPhone(this);
        String cert=getSharedPreferences("mac",0).getString("cert","");
        long age=Math.max(0,System.currentTimeMillis()-at)/60000;
        boolean changed=phone&&!cert.equals(p.getString("receiver",""));
        String key=cert+" "+age+" "+changed+" "+status+" "+at+" "+sent+" "+phone+" "+DayPulseService.permitted(this);
        if(preserve&&key.equals(shown))return;
        shown=key;
        menu.clear(preserve);
        boolean recent=System.currentTimeMillis()-at<86400000L&&at>0;
        if(changed&&(enabled||p.contains("receiver")||recent)){
            menu.fixed();
            menu.alert("New phone");
            menu.body("Share the last day of pulse readings or send only new readings?");
            menu.pair("Share",()->choose(cert,true),"Start fresh",()->choose(cert,false));
            return;
        }
        Runnable stop=()->{DayPulseService.stop(this);draw(false);};
        if(details){
            menu.title("All-day pulse");
            menu.body(status);
            if(phone)menu.body(sent==0?"Waiting for phone sync":"Synced through "+time(sent));
            if(enabled)menu.button("Turn off",false,stop);
            menu.body("Up to once a minute · Extra battery. Pauses on charger or at 15%.");
            menu.body("Last day kept on watch."+(phone?"":" Watch only."));
            menu.body("Pulse only. No rhythm alerts or ECG.");
            menu.button("Back",false,()->{details=false;draw(false);});
            return;
        }
        menu.fixed();
        String summary=switch(status){
            case "Recording wrist pulse" -> "Active";
            case "Waiting for wrist signal" -> "Waiting";
            case "Sensor unavailable · Retrying" -> "Retrying";
            case "Check watch storage" -> "Check storage";
            default -> status.startsWith("Paused")?"Paused":status;
        };
        menu.cap(summary,Look.SOFT).setContentDescription(status);
        menu.line(recent?p.getInt("bpm",0)+" BPM":"— BPM",Look.GLASS,24);
        menu.cap(!recent?"No recent pulse":age==0?"Just now":age<60?age+" min ago":age/60+" h ago",Look.SOFT);
        if(enabled&&service!=null)menu.single("Turn off",false,stop);
        else if(!NightSchedule.allowed(this,NightSchedule.HEART))
            menu.single("Allow pulse",true,()->requestPermissions(new String[]{NightSchedule.HEART},11));
        else if(!NightSchedule.allowed(this,NightSchedule.BACKGROUND))
            menu.single("Allow background",true,()->requestPermissions(new String[]{NightSchedule.BACKGROUND},12));
        else menu.single(enabled?"Resume":"Turn on",true,()->{
            var edit=p.edit().putBoolean("on",true);
            if(!p.contains("receiver")&&!recent){
                boolean same=phone&&Look.toPhone(this)&&cert.equals(getSharedPreferences("mac",0).getString("cert",""));
                edit.putString("receiver",same?cert:"");
            }
            edit.apply();
            try{DayPulseService.start(this);}catch(RuntimeException e){Toast.makeText(this,"Check sensor permissions",Toast.LENGTH_LONG).show();}
            draw(false);
        });
        var sync=menu.pair("Sync",()->{
            if(service!=null)service.sync();
            Toast.makeText(this,"Checking phone link",Toast.LENGTH_SHORT).show();
        },"Details",()->{details=true;draw(false);});
        sync.setEnabled(phone&&enabled&&service!=null&&!changed);
    }
}
