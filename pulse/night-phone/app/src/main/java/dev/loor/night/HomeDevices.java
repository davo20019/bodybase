package dev.loor.night;

import android.app.*;
import android.content.*;
import java.io.*;
import java.util.*;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only interactive manager requests use this channel. Recordings have their own durable outbox. */
final class HomeDevices {
    static final String[] ACCESSORIES={"cuff","meter","scale","cpap"};
    static final String[] NAMES={"Blood pressure cuff","Blood sugar meter","Scale","CPAP machine"};
    static final Class<?>[] SCREENS={CuffActivity.class,MeterActivity.class,ScaleActivity.class,AirActivity.class};
    static boolean paired(Context c){return c.getSharedPreferences("mac",0).contains("token");}
    static JSONObject args(String... pairs){
        var result=new JSONObject();
        try{for(int i=0;i<pairs.length;i+=2)result.put(pairs[i],pairs[i+1]);}
        catch(JSONException e){throw new IllegalArgumentException(e);}
        return result;
    }
    static JSONObject inventory(Context c,String accepted)throws JSONException{
        var values=new JSONObject();
        SharedPreferences[] prefs={PressureSync.prefs(c),MeterService.prefs(c),ScaleService.prefs(c),AirStore.prefs(c)};
        for(int i=0;i<prefs.length;i++){
            var p=prefs[i];
            if(p.contains("address"))values.put(ACCESSORIES[i],i==3?"saved":p.getBoolean("enabled",false)?"enabled":"paused");
        }
        return new JSONObject().put("accessories",values).put("accepted",accepted);
    }
    static JSONObject request(Context c,String action,JSONObject body)throws Exception{
        var command=new JSONObject().put("devices",action).put("body",body);
        JSONObject[] result={null};
        Push.connected(c,(socket,out)->{
            socket.setSoTimeout(action.equals("inspect")||action.equals("scan")?32000:6500);
            out.write((command.toString()+"\n").getBytes(UTF_8));out.flush();
            String line=new BufferedReader(new InputStreamReader(socket.getInputStream(),UTF_8)).readLine();
            if(line==null||line.length()>262144)throw new IOException();
            result[0]=new JSONObject(line);
        });
        return result[0];
    }
    static void check(MainActivity a){
        if(!paired(a))return;
        var c=a.getApplicationContext();
        new Thread(()->{
            try{
                var state=request(c,"phone",inventory(c,null));
                int i=Arrays.asList(ACCESSORIES).indexOf(state.optString("setup"));
                if(i<0)return;
                a.getWindow().getDecorView().postDelayed(()->{
                    if(a.isFinishing()||a.isDestroyed()||!a.hasWindowFocus()||Listen.running)return;
                    new AlertDialog.Builder(a).setTitle("Set up "+NAMES[i]+"?")
                        .setMessage("Your Mac requested setup. Continue on this phone?")
                        .setNegativeButton("Dismiss",(d,k)->ack(c,i))
                        .setPositiveButton("Continue",(d,k)->{ack(c,i);a.startActivity(new Intent(a,SCREENS[i]));}).show();
                },350);
            }catch(Exception ignored){}
        }).start();
    }
    static void ack(Context c,int index){
        new Thread(()->{try{request(c,"phone",inventory(c,ACCESSORIES[index]));}catch(Exception ignored){}}).start();
    }
}
