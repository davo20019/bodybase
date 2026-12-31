package dev.loor.night;

import java.util.function.IntConsumer;
import org.json.JSONObject;

/** One cancellable foreground turn. The model and the tool dispatcher own their respective formats. */
final class AskLoop {
    static final int VERIFYING=-1, REPHRASING=-2, EXPLAINING=-3;
    interface Generate {String next(String prompt)throws Exception;}
    interface Dispatch {JSONObject step(String reply,String state)throws Exception;}

    /** Optional synthesis. Model or validation failures leave the calculated answer usable. */
    static JSONObject explain(JSONObject result,Generate model,Dispatch tools,IntConsumer progress){
        try{
            if(Thread.currentThread().isInterrupted())return null;
            var step=tools.step("","");
            while(step.has("prompt")){
                if(Thread.currentThread().isInterrupted())return null;
                var state=step.getJSONObject("state");
                progress.accept(switch(state.getString("review")){
                    case "revise" -> REPHRASING;
                    case "check" -> VERIFYING;
                    default -> EXPLAINING;
                });
                String raw=model.next(step.getString("prompt"));
                if(Thread.currentThread().isInterrupted())return null;
                if(raw==null)return result;
                step=tools.step(raw,state.toString());
            }
            if(step.has("explanation")){
                String fact=step.getString("explanation");
                String proof=step.getString("proof");
                String text=result.getString("text");
                boolean overview=result.optString("context").endsWith(" OVERVIEW");
                result.put("text",overview?fact+"\n\n"+text:text+"\n\n"+fact);
                result.put("details",result.optString("details")+"\n\n"+proof);
            }
        }catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            return null;
        }catch(Exception unavailable){
            // The source response remains authoritative if the optional step is unavailable.
        }finally{
            result.remove("basis");
            result.remove("eligible");
        }
        return result;
    }

    static JSONObject run(String prompt,Generate model,Dispatch tools,IntConsumer progress)throws Exception{
        String state="{}";
        while(!Thread.currentThread().isInterrupted()){
            String reply=model.next(prompt);
            if(reply==null||Thread.currentThread().isInterrupted())return null;
            var step=tools.step(reply,state);
            if(!step.has("prompt"))return step;
            var next=step.getJSONObject("state");
            progress.accept(next.has("retry_reason")?REPHRASING:
                next.has("review")?VERIFYING:next.getJSONArray("results").length());
            state=next.toString();
            prompt=step.getString("prompt");
        }
        return null;
    }
}
