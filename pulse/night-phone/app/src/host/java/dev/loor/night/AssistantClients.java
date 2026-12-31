package dev.loor.night;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

/** Display labels from the Mac. Authorization stays with the paired computer. */
final class AssistantClients {
    private final NightUi ui;
    private final LinearLayout root, rows;
    private final TextView summary, detail;
    private String rendered="";

    AssistantClients(NightUi ui,LinearLayout parent){
        this.ui=ui;
        root=ui.stack(false);
        parent.addView(root,ui.full(10));
        summary=ui.text("",NightUi.BODY,NightUi.INK,true);
        root.addView(summary,ui.full(0));
        rows=ui.group(root,10);
        detail=ui.note(root,"",10);
        hide();
    }

    void hide(){root.setVisibility(View.GONE);}

    private static String name(String id){
        return switch(id){
            case "chatgpt" -> "ChatGPT Desktop";
            case "codex" -> "Codex";
            case "claude" -> "Claude Code";
            case "desktop" -> "Claude Desktop";
            case "aidaemon" -> "AIDaemon";
            case "custom" -> "Other MCP client";
            default -> "Unidentified client";
        };
    }

    void display(JSONObject activity,boolean paused){
        root.setVisibility(View.VISIBLE);
        String state=paused+" "+activity;
        if(state.equals(rendered))return;
        rendered=state;
        rows.removeAllViews();
        JSONArray clients=activity.optJSONArray("clients");
        int count=clients==null?0:clients.length(), connected=0;
        long updated=activity.optLong("updated");
        rows.setVisibility(count==0?View.GONE:View.VISIBLE);
        for(int i=0;i<count;i++){
            JSONObject entry=clients.optJSONObject(i);
            if(entry==null)continue;
            String id=entry.optString("id");
            boolean active=!paused&&entry.optBoolean("connected");
            if(active)connected++;
            long last=entry.optLong("last");
            var row=ui.row(rows,R.drawable.ic_laptop,NightUi.SOFT,name(id),
                last>0?"Last request · "+Latest.when(ui.a,last):"No data requested this session",null);
            row.state(paused?"Paused":active?"Connected":id.equals("unknown")?"Seen":"Enabled",
                active?NightUi.INK:NightUi.SOFT);
        }
        if(count==0){
            ui.set(summary,updated==0?"Waiting for a client list":"No AI clients enabled");
            ui.set(detail,paused?"Resume access to refresh the list.":
                updated==0?"Open AI Assistants on your Mac and tap Refresh. Both devices need the updated BodyReadout app.":
                "Enable a client in BodyReadout → AI Assistants on your Mac.");
        }else{
            ui.set(summary,paused?"Last known clients · Paused":connected+" connected · "+count+" listed");
            ui.set(detail,(updated==0?"This client did not share its name.":"Mac list updated · "+Latest.when(ui.a,updated))
                +(paused?"":"\nConnected means the client checked in within 90 seconds. Requests include automatic data checks."));
        }
    }
}
