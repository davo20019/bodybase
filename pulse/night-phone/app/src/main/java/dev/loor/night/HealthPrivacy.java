package dev.loor.night;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import static dev.loor.night.NightUi.*;

/** Opened from Settings and by Health Connect, which requires the full policy to be here. */
public final class HealthPrivacy extends Activity {
    private NightUi u;
    private LinearLayout body;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        u=new NightUi(this);
        var root=u.stack(false);u.insets(root);
        u.topBar(root,"Health data privacy",null,null);
        var scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        body=u.stack(false);u.pad(body,20,12);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        boolean local=PhoneHost.LOCAL;
        block(R.drawable.ic_health,"What’s read","Oxygen from Samsung Health. If you allow it: sleep, breathing rate, heart rate variability and skin temperature."
            +(local?" Heart rate comes from your watch.":""));
        block(local?R.drawable.ic_phone:R.drawable.ic_laptop,"Where it’s stored",local?"In this app on your phone.":"On your paired Mac, until you remove it.");
        block(R.drawable.ic_shield,"Who sees it",local?"Only you, unless you export it, share it or connect an assistant.":"Only your paired Mac, over encrypted Wi-Fi. No cloud service receives it.");
        block(R.drawable.ic_close,"Turn off","Revoke access in Health Connect. Samsung Health has its own permission.");
        var manage=u.button("Open Health Connect",false);body.addView(manage,u.full(14));
        manage.setOnClickListener(v->manage());
        var more=u.button("Full policy",false);body.addView(more,u.full(10));
        var policy=u.note(body,policy(),14);policy.setVisibility(View.GONE);
        more.setOnClickListener(v->{
            boolean open=policy.getVisibility()!=View.VISIBLE;
            policy.setVisibility(open?View.VISIBLE:View.GONE);
            more.setText(open?"Hide full policy":"Full policy");
        });
    }
    private void block(int icon,String title,String text){
        u.row(u.group(body,12),icon,ACCENT,title,text,null);
    }
    @android.annotation.TargetApi(34)
    private void manage(){
        try{
            startActivity(new Intent(android.health.connect.HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS)
                .putExtra(Intent.EXTRA_PACKAGE_NAME,getPackageName()));
        }catch(RuntimeException e){
            try{startActivity(new Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS"));}
            catch(RuntimeException ignored){Toast.makeText(this,"Open Health Connect in Android settings",Toast.LENGTH_LONG).show();}
        }
    }
    private static String policy(){
        return PhoneHost.LOCAL?
                "All-day heart rate uses the paired BodyReadout watch directly. Up to one pulse sample per minute is kept privately on each device for a rolling day, pruned on the next read or sync. Optional sync reminders run locally. Turn off recording on your watch and reminders on the phone. \n\nBodyReadout reads selected oxygen readings through Health Connect. \n\nOptional permissions add sleep, breathing, heart rate variability and skin temperature. Preview readings stay in memory until you import them. Automatic import checks recent nights in the background. Records stay in this app on your phone unless you choose to export or share them. \n\nRevoke read permissions in Health Connect. Direct Samsung imports require separate permission in Samsung Health. Microphone access is separate.":
                "BodyReadout reads oxygen saturation from Samsung Health through Health Connect for a night you select. \n\nOptional permissions add Samsung sleep stages, breathing rate, heart rate variability and skin temperature changes to automatic sync. Checks also send the time window and availability to your Mac. No health records are changed. The preview stays in memory. Tap Send or enable automatic sync to send times, percentages, source and time window over encrypted Wi-Fi to your paired Mac. Automatic sync rechecks recent nights in the background and can be turned off in Settings → Samsung Health. No cloud service receives these readings. The Mac keeps them in its BodyReadout oxygen directory until you remove them. \n\nRevoke read access at any time in Health Connect. The optional Samsung Health Data SDK imports oxygen and skin temperature intervals directly from Samsung Health using separate read access. Revoke these permissions in Samsung Health. The Mac stores them under BodyReadout Health/health. Microphone permission is separate.";
    }
}
