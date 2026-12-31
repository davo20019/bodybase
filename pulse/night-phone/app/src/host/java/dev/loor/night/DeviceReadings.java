package dev.loor.night;

import android.content.Context;
import org.json.JSONException;
import org.json.JSONObject;

/** Local adapter entry point for final, owner-selected readings. Call off the UI thread.
 * The Python host validates units and fields and rejects conflicting timestamps. */
final class DeviceReadings {
    private DeviceReadings(){}
    static void save(Context context,String profile,long at,JSONObject values)throws JSONException{
        if(GuestMode.get(context).state().active()||PhoneHost.paused(context))
            throw new IllegalStateException("Saving is paused");
        var packet=new JSONObject().put("kind","measurement-v1").put("profile",profile)
            .put("at",at).put("values",values);
        PhoneHost.call(context,"save",packet.toString());
    }
}
