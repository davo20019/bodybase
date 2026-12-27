package dev.loor.night;
import android.app.*;
import android.os.Bundle;
public final class HealthPrivacy extends Activity {
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        new AlertDialog.Builder(this).setTitle("Blood oxygen privacy")
            .setMessage("BodyReadout reads oxygen saturation from Samsung Health through Health Connect for a night you select. Optional permissions add Samsung sleep stages, breathing rate, heart rate variability and skin temperature changes to automatic sync. Checks also send the time window and availability to your Mac. No health records are changed. The preview stays in memory. Tap Send or enable automatic sync to send times, percentages, source and time window over encrypted Wi-Fi to your paired Mac. Automatic sync rechecks recent nights in the background and can be turned off on the main screen. No cloud service receives these readings. The Mac keeps them in its BodyReadout oxygen directory until you remove them. Revoke read access at any time in Health Connect. The optional Samsung Health Data SDK imports oxygen and skin temperature intervals directly from Samsung Health using separate read access. Revoke these permissions in Samsung Health. The Mac stores them under BodyReadout Health/health. Microphone permission is separate.")
            .setPositiveButton("Close",(d,w)->finish()).setOnCancelListener(d->finish()).show();
    }
}
