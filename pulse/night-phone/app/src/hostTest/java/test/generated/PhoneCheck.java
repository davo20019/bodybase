package test.generated;
import com.chaquo.python.*;
import com.chaquo.python.android.AndroidPlatform;
import android.app.*;
import android.os.*;
import java.io.*;
import java.util.UUID;
public class PhoneCheck extends Instrumentation {
    public void onCreate(Bundle args){super.onCreate(args);start();}
    public void onStart(){
        Bundle out=new Bundle();
        String step="start";
        try{
            var ctx=getTargetContext();
            if(!ctx.getPackageName().equals("dev.loor.night.preview"))throw new IllegalStateException();
            if(!Python.isStarted())Python.start(new AndroidPlatform(ctx));
            var py=Python.getInstance();
            var dir=new File(ctx.getCacheDir(),UUID.randomUUID().toString());
            if(!dir.mkdirs())throw new IOException();
            var m=py.getModule("phone_host");
            m.callAttr("start",dir.getAbsolutePath());
            var request=new File(ctx.getCacheDir(),"generated-roundtrip");
            var pairing=new File(request,"link-test");
            if(pairing.isFile()){
                step="link pairing";
                var args=java.nio.file.Files.readAllLines(pairing.toPath());
                var pass=args.get(2);
                m.callAttr("desktop","pair","10.0.2.2",args.get(0),args.get(1));
                step="link import";
                m.callAttr("desktop","import",pass);
                step="link workout";
                m.callAttr("desktop","sync");
                m.callAttr("desktop","sync");
                step="link backup";
                dev.loor.night.BackupCheck.run(ctx,dir,pass);
                step="link new entry";
                var phoneEntry=new org.json.JSONObject().put("kind","glucose-v2").put("at",System.currentTimeMillis())
                    .put("when","bedtime").put("source","manual").put("mg_dl",90+6)
                    .put("revision",0).put("id",UUID.randomUUID().toString());
                m.callAttr("save",phoneEntry.toString());
                step="link return";
                String receipt=m.callAttr("desktop","return",pass).toString();
                if(receipt.length()!=12)throw new AssertionError();
                if(!m.callAttr("desktop","code").toString().equals(receipt))throw new AssertionError();
                out.putString("result","Verified migration and return");
                finish(Activity.RESULT_OK,out);
                return;
            }
            if(new File(request,"returned.brh").isFile()){
                step="desktop exchange";
                var pass=new String(java.nio.file.Files.readAllBytes(new File(request,"test-pass").toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
                try(var fd=ParcelFileDescriptor.open(new File(request,"history.brh"),ParcelFileDescriptor.MODE_READ_ONLY)){
                    m.callAttr("recover",Integer.toString(fd.getFd()),pass);
                }
                try(var fd=ParcelFileDescriptor.open(new File(request,"returned.brh"),ParcelFileDescriptor.MODE_READ_ONLY)){
                    m.callAttr("reconcile",Integer.toString(fd.getFd()),pass);
                }
                step="merged count";
                if(new org.json.JSONObject(m.callAttr("history").toString()).getJSONArray("readings").length()!=3)
                    throw new AssertionError();
                step="protect newer phone entry";
                var newer=new org.json.JSONObject().put("kind","glucose-v2").put("at",System.currentTimeMillis())
                    .put("when","fasting").put("source","manual").put("mg_dl",90+3)
                    .put("revision",0).put("id",UUID.randomUUID().toString());
                m.callAttr("save",newer.toString());
                try(var fd=ParcelFileDescriptor.open(new File(request,"returned.brh"),ParcelFileDescriptor.MODE_READ_ONLY)){
                    try{
                        m.callAttr("reconcile",Integer.toString(fd.getFd()),pass);
                        throw new AssertionError();
                    }catch(PyException expected){
                        if(!expected.getMessage().contains("Changed history"))throw expected;
                    }
                }
                out.putString("result","Accepted matching history and rejected stale exchange.");
                finish(Activity.RESULT_OK,out);
                return;
            }
            step="glucose";
            var sample=new org.json.JSONObject().put("kind","glucose-v2").put("at",System.currentTimeMillis()).put("when","fasting")
                .put("source","manual").put("mg_dl",90+5).put("revision",0).put("id",UUID.randomUUID().toString());
            m.callAttr("save",sample.toString());
            step="offline inputs";
            long end=System.currentTimeMillis(),a=end-3600000L;
            var id=UUID.randomUUID().toString();
            var packets=new String[]{
                "{'kind':'glucose-v1','source':'Accu-Chek Guide','mg_dl':102,'when':null,'at':"+a+"}",
                "{'kind':'pressure-v1','at':"+a+",'source':'A&D UA-651BLE','systolic':120,'diastolic':80,'irregular':false,'pulse':null}",
                "{'kind':'weight-v1','at':"+a+",'source':'RENPHO ES-CS20M','kg':70}",
                "{'kind':'stage','start':"+a+",'end':"+end+",'records':[["+a+",'light',"+end+"]]}",
                "{'kind':'hrv','start':"+a+",'end':"+end+",'records':[["+a+",42]]}",
                "{'kind':'respiration','start':"+a+",'end':"+end+",'records':[["+a+",15]]}",
                "{'kind':'temperature','start':"+a+",'end':"+end+",'records':[["+a+",35]]}",
                "{'kind':'oxygen-v1','start':"+a+",'end':"+end+",'source':'com.sec.android.app.shealth','records':[["+a+",98]]}",
                "{'kind':'oxygen-series-v1','start':"+a+",'end':"+end+",'records':[["+a+","+(a+600000)+",98,96,99]]}",
                "{'kind':'skin-series-v1','start':"+a+",'end':"+end+",'records':[["+a+","+end+",32,31,33]]}",
                "{'kind':'cpap-summary-v1','at':"+end+",'days':[{'start':"+(end-86400000)+",'end':"+end+",'minutes':60}]}",
                "{'kind':'cpap-v1','at':"+a+",'test':true,'blocks':[{'received_ms':"+a+",'device_ms':"+a+",'interval_ms':200,'Leak':[0]}]}",
                "{'id':'"+id+"','part':0,'frames':[["+a+",1,2,3]]}",
                "{'kind':'breathing-v1','id':'"+id.replace("-","")+"','base':"+a+",'camera':[],'mic':null}",
                "{'kind':'phone-use-v1','day':'"+java.time.LocalDate.now()+"','start':"+(end-86400000)+",'end':"+end+
                    ",'until':"+end+",'apps':[['example.generated','Generated']],'uses':[[0,"+a+","+end+"]],'unlocks':1}"
            };
            for(int i=0;i<packets.length;i++){
                step="input "+i;
                String payload=packets[i].replace((char)39,(char)34);
                m.callAttr("save",payload);m.callAttr("save",payload);
            }
            step="local assistant tools";
            String plan="AVERAGE 7 FASTING PRESSURE WEIGHT";
            var assistantReply=new org.json.JSONObject(m.callAttr("ask_data",plan,"kg").toString());
            if(!assistantReply.getString("context").equals(plan)||!assistantReply.getString("text").contains("mmHg")
                ||!assistantReply.getString("text").contains("mg/dL")||!assistantReply.getString("text").contains("kg")
                ||!m.callAttr("ask_data","SAVE 3 SLEEP","kg").toString().isEmpty())throw new AssertionError();
            step="verify an explanation";
            var example=new org.json.JSONObject("{'text':'Generated','basis':{'series':{'WORKOUT':"+
                "{'2020-01-01':15,'2020-01-02':45}},'unit':'kg','matched':false,'scope':'','rank':null}}");
            var explain=new org.json.JSONObject(m.callAttr("ask_explanation","What stands out?",example.toString(),"kg","","").toString());
            String revision="Your busiest day accounted for 75% of your total recorded workout time.";
            for(String reply:new String[]{"F1","There was 99% more exercise.",revision,"YES"}){
                explain=new org.json.JSONObject(m.callAttr("ask_explanation","","","kg",reply,explain.getJSONObject("state").toString()).toString());
                if(reply.contains("99%")&&(!explain.getJSONObject("state").getString("review").equals("revise")
                    ||explain.toString().contains("99%")))throw new AssertionError("Retry leaked the rejected draft");
            }
            if(!explain.getString("explanation").equals(revision)||!explain.getString("proof").contains("Revised and verified"))
                throw new AssertionError("Unverified comparison");
            step="dynamic local tools";
            String question="Compare my sleeping across every recorded night";
            var resolved=new org.json.JSONObject(m.callAttr("ask_step",question,"","NONE","{}","kg").toString());
            resolved=new org.json.JSONObject(m.callAttr("ask_step",question,"","SLEEP",
                resolved.getJSONObject("state").toString(),"kg").toString());
            var review=resolved.getJSONObject("state");
            if(!review.getString("review").equals("operation"))throw new AssertionError();
            resolved=new org.json.JSONObject(m.callAttr("ask_step",question,"","DAILY",review.toString(),"kg").toString());
            if(!resolved.getString("plan").equals("DAILY ALL SLEEP"))throw new AssertionError();
            var nights=new org.json.JSONObject(m.callAttr("ask_data","DAILY ALL SLEEP","kg").toString());
            if(!nights.getString("details").contains("1 h 00 min"))throw new AssertionError();
            var lookup=new org.json.JSONObject(m.callAttr("ask_step","What synced?","","TOOL arrivals {}","{}","kg").toString());
            if(!lookup.getString("prompt").contains("watch_minutes")||
                lookup.getJSONObject("state").getJSONArray("results").length()!=1)throw new AssertionError();
            step="local table and follow-up";
            var turn=new org.json.JSONObject();
            for(String raw:new String[]{"LOOKUP","FASTING WEIGHT","COUNT"}){
                turn=new org.json.JSONObject(m.callAttr("ask_step","How many dates in the last 7 days?",
                    "",raw,turn.has("state")?turn.getJSONObject("state").toString():"{}","kg").toString());
            }
            if(!turn.getString("text").contains("1 matching date"))throw new AssertionError();
            String topic=turn.getString("context");
            var follow=new org.json.JSONObject().put("prior",turn.getJSONArray("memory"));
            for(String raw:new String[]{"LOOKUP","SAME","LIST"}){
                turn=new org.json.JSONObject(m.callAttr("ask_step","List those readings",topic,raw,follow.toString(),"kg").toString());
                follow=turn.optJSONObject("state");
            }
            if(!turn.getString("text").contains("mg/dL")||!turn.getString("text").contains("kg"))throw new AssertionError();
            var original=m.callAttr("history").toString();
            step="training preferences";
            m.callAttr("set_preferences","km","[\"wrist\"]");
            if(!m.callAttr("preferences").toString().contains("wrist"))throw new AssertionError();
            step="meal image";
            var image=android.graphics.Bitmap.createBitmap(80,64,android.graphics.Bitmap.Config.ARGB_8888);
            var bytes=new ByteArrayOutputStream();
            image.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,bytes);
            image.recycle();
            var meal=new org.json.JSONObject().put("kind","meal-v2").put("at",System.currentTimeMillis())
                .put("id",UUID.randomUUID().toString()).put("note","generated")
                .put("jpegs",new org.json.JSONArray().put(java.util.Base64.getEncoder().encodeToString(bytes.toByteArray())));
            m.callAttr("save",meal.toString());
            step="replay";
            var block=new org.json.JSONObject().put("kind","audio-v1").put("at",System.currentTimeMillis())
                .put("id",UUID.randomUUID().toString()).put("days",1)
                .put("pcm",java.util.Base64.getEncoder().encodeToString(new byte[31200]));
            m.callAttr("save",block.toString());
            step="export";
            var pass=UUID.randomUUID().toString();
            var backup=new File(dir,"archive");
            try(var fd=ParcelFileDescriptor.open(backup,ParcelFileDescriptor.MODE_CREATE|ParcelFileDescriptor.MODE_WRITE_ONLY)){
               m.callAttr("backup",Integer.toString(fd.getFd()),pass);
            }
            // Optional external runner checks desktop interoperability using only this synthetic export.
            if(request.isDirectory()){
                java.nio.file.Files.copy(backup.toPath(),new File(request,"history.brh").toPath());
                java.nio.file.Files.write(new File(request,"test-pass").toPath(),pass.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            step="verify backup independently";
            try(var fd=ParcelFileDescriptor.open(backup,ParcelFileDescriptor.MODE_READ_ONLY)){
                m.callAttr("verify",Integer.toString(fd.getFd()),pass);
            }
            if(!m.callAttr("history").toString().equals(original))throw new AssertionError();
            step="protect existing history";
            try(var fd=ParcelFileDescriptor.open(backup,ParcelFileDescriptor.MODE_READ_ONLY)){
                try{
                    m.callAttr("recover",Integer.toString(fd.getFd()),pass);
                    throw new AssertionError();
                }catch(PyException expected){
                    if(!expected.getMessage().contains("empty installation"))throw expected;
                }
            }
            step="restore";
            if(!new File(dir,"history").renameTo(new File(dir,"saved")))throw new IOException();
            if(!new File(dir,"history/health").mkdirs()||!new File(dir,"history/tracker").mkdirs())throw new IOException();
            try(var fd=ParcelFileDescriptor.open(backup,ParcelFileDescriptor.MODE_READ_ONLY)){
               m.callAttr("recover",Integer.toString(fd.getFd()),pass);
            }
            if(!m.callAttr("history").toString().equals(original))throw new AssertionError();
            step="generated night";
            String sid=UUID.randomUUID().toString();
            for(int part=0;part<11;part++){
                var head=new org.json.JSONObject().put("format",1).put("session",sid).put("mode","night")
                    .put("part",part).put("final",part==10).put("epoch_ms",a)
                    .put("sensors",new org.json.JSONArray().put(new org.json.JSONObject()
                        .put("id",21).put("name","generated").put("type","hr")));
                var text=new StringBuilder(head.toString()).append("\n");
                for(int i=0;i<60;i++)text.append((60L*part+i)*1000000000L).append(" 0 3 ").append(60+i%5).append("\n");
                if(part==10)text.append("660000000000 -2 0 1\n");
                var buf=new ByteArrayOutputStream();
                try(var gzip=new java.util.zip.GZIPOutputStream(buf)){
                    gzip.write(text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                py.getModule("archive").callAttr("store",m.get("home"),py.getBuiltins().callAttr("bytes",buf.toByteArray()));
            }
            step="morning report";
            m.callAttr("maintenance");
            step="oxygen report";
            var index=new File(dir,"history/health/reports/.dashboard.json");
            var summary=new org.json.JSONArray(new String(java.nio.file.Files.readAllBytes(index.toPath()),java.nio.charset.StandardCharsets.UTF_8))
                .getJSONObject(0).getJSONObject("oxygen_summary");
            var intervals=summary.getJSONObject("intervals");
            if(intervals.getInt("count")!=1||intervals.getDouble("covered_min")!=10||
               intervals.getDouble("gap_min")!=1||intervals.getDouble("average_pct")!=98||
               summary.getJSONObject("individual").getInt("possible_summary_count")!=1)
                throw new AssertionError();
            step="unchanged overnight cache";
            var cached=new File(dir,"history/health/reports/.cache/"+sid+".json");
            long analysisTime=cached.lastModified(), indexTime=index.lastModified();
            if(analysisTime==0||indexTime==0)throw new AssertionError();
            for(int passNumber=0;passNumber<2;passNumber++){
                for(String kind:new String[]{"oxygen-check","respiration-check"}){
                    m.callAttr("save",new org.json.JSONObject().put("kind",kind).put("start",a)
                        .put("end",end+passNumber).put("count",passNumber).toString());
                }
                m.callAttr("maintenance");
                if(cached.lastModified()!=analysisTime||index.lastModified()!=indexTime)throw new AssertionError();
            }
            step="saved overview";
            for(int attempt=0;attempt<2;attempt++){
                String url=m.callAttr("dashboard","").toString();
                try(var in=new java.net.URL(url).openStream()){
                    var reader=new java.io.BufferedReader(new InputStreamReader(in));
                    String line;
                    while((line=reader.readLine())!=null&&!line.startsWith("let night=")){}
                    if(line==null||!new org.json.JSONObject(line.substring(10)).getBoolean("overviewOnly"))
                        throw new AssertionError();
                }finally{m.callAttr("close_dashboard");}
            }
            if(cached.lastModified()!=analysisTime||index.lastModified()!=indexTime)throw new AssertionError();
            step="changed overnight input";
            m.callAttr("save",new org.json.JSONObject().put("kind","hrv").put("start",a).put("end",end)
                .put("records",new org.json.JSONArray().put(new org.json.JSONArray().put(a).put(41))).toString());
            m.callAttr("maintenance");
            if(cached.lastModified()==analysisTime)throw new AssertionError();
            step="local pages";
            for(String s:new String[]{"routes","history","strength","tv",""}){
                String url=m.callAttr("dashboard",s).toString();
                try{
                    if(s.equals("routes"))url+="/list";
                    if(s.equals("tv")){
                        var denied=(java.net.HttpURLConnection)new java.net.URL(url.replaceFirst("/tv$","/workouts")).openConnection();
                        try{if(denied.getResponseCode()!=404)throw new AssertionError();}
                        finally{denied.disconnect();}
                        url=url.replaceFirst("/tv$","/state?map=none");
                    }
                    try(var in=new java.net.URL(url).openStream()){
                        var text=new java.io.BufferedReader(new InputStreamReader(in)).readLine();
                        if(text.isEmpty()||s.equals("routes")&&!text.contains("acadia"))throw new AssertionError();
                    }
                }finally{m.callAttr("close_dashboard");}
            }
            step="guided strength and watch handoff";
            String strength=m.callAttr("dashboard","strength").toString();
            try{
                var json=py.getModule("json");
                for(String action:new String[]{"start","finish"}){
                    var post=(java.net.HttpURLConnection)new java.net.URL(strength+"/"+action).openConnection();
                    post.setRequestProperty("X-Workout","1");
                    post.setDoOutput(true);
                    try(var stream=post.getOutputStream()){stream.write("{}".getBytes());}
                    try(var input=post.getInputStream()){
                        var state=new org.json.JSONObject(new String(input.readAllBytes()));
                        if(action.equals("start")){
                            var prompt=new org.json.JSONObject(json.callAttr("dumps",m.callAttr("watch_strength","current")).toString());
                            if(!prompt.getString("key").equals(state.getString("set_key")))throw new AssertionError();
                            String set=prompt.getString("key")+" 7 ok";
                            for(String expected:new String[]{"saved","changed"}){
                                var reply=new org.json.JSONObject(json.callAttr("dumps",m.callAttr("watch_strength",set)).toString());
                                if(!expected.equals(reply.getString("status")))throw new AssertionError();
                            }
                        }else if(state.getBoolean("active"))throw new AssertionError();
                    }finally{post.disconnect();}
                }
            }finally{m.callAttr("close_dashboard");}
            step="watch";
            m.callAttr("watch_link","10.0.1.1");
            if(request.isDirectory()){
                step="private display link";
                var manager=ctx.getSystemService(android.net.ConnectivityManager.class);
                var properties=manager.getLinkProperties(manager.getActiveNetwork());
                var link=properties.getLinkAddresses().stream().filter(x->x.getAddress() instanceof java.net.Inet4Address
                    &&x.getAddress().isSiteLocalAddress()).findFirst().orElseThrow();
                var info=new org.json.JSONObject(m.callAttr("open_mcp",link.getAddress().getHostAddress(),"display").toString());
                try{
                    var actual=m.callAttr("screen_check",info.getString("endpoint")).toString();
                    if(!actual.equals(info.getString("fingerprint")))throw new AssertionError();
                    String url=m.callAttr("screen_pair",info.getString("code")).toString();
                    try(var in=new java.net.URL(url.replaceFirst("/tv$","/state?map=none")).openStream()){
                        var output=new java.io.BufferedReader(new InputStreamReader(in)).readLine();
                        if(!new org.json.JSONObject(output).has("live"))throw new AssertionError();
                    }
                    for(String denied:new String[]{"workouts","health","devices","mcp","strength/state","routes/list"}){
                        try{
                            m.get("screen").callAttr("read",denied);
                            throw new AssertionError();
                        }catch(PyException expected){
                            if(!expected.getMessage().contains("Unavailable display"))throw expected;
                        }
                    }
                }finally{
                    m.callAttr("screen_close");
                    m.callAttr("close_mcp");
                }
            }
            step="queries";
            py.getModule("local_mcp");
            var queries=py.getModule("bodyreadout.queries");
            for(String report:new String[]{"blood_sugar","body_weight","blood_pressure","meal_glucose","phone_use",
                    "training_summary","list_workouts","workout_recovery","watch_recordings","sleep_and_recovery",
                    "pulse_nights","pulse_trends","compare_nights"}){
                step=report;
                queries.callAttr(report);
            }
            out.putString("result","Generated Android history, encrypted restore, private pages, watch keys and report passed.");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable e){
            out.putString("result",step+" "+e.getClass().getName()+(e instanceof PyException?" "+e.getMessage().split(":")[0]:""));
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}
