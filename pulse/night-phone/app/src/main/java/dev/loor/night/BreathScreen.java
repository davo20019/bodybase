package dev.loor.night;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import static dev.loor.night.NightUi.*;

/** One main action per state. The camera surface is only visible while open. */
final class BreathScreen {
    final NightUi u;
    final ScrollView scroll;
    final LinearLayout content;
    final TextView phase,title,hint,primary,secondary,stopBtn,caption,feedback,time;
    final View back;
    final TextureView preview;
    final FrameLayout stage;
    final View guide;
    final LinearLayout prep,notice;
    final ImageView badge;
    final TextView headline,explain;
    final ProgressBar progress;
    final View[] bars=new View[3];

    BreathScreen(Activity a){
        u=new NightUi(a);
        LinearLayout root=u.stack(false);u.insets(root);
        phase=u.text("",NightUi.SMALL,SOFT,true);phase.setGravity(Gravity.END);
        var headerBar=u.topBar(root,"Breathing check",phase,null);
        back=headerBar.getChildAt(0);title=(TextView)headerBar.getChildAt(1);
        scroll=new ScrollView(a);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        content=u.stack(false);u.pad(content,20,12);scroll.addView(content);
        var track=u.stack(true);
        for(int i=0;i<3;i++){
            bars[i]=new View(a);var lp=new LinearLayout.LayoutParams(0,u.dp(4),1);
            if(i>0)lp.leftMargin=u.dp(6);track.addView(bars[i],lp);
        }
        content.addView(track,u.full(2));
        hint=u.note(content,"",9);
        prep=u.group(content,18);
        u.row(prep,R.drawable.ic_watch,ACCENT,"Wear your watch","Snug and connected",null);
        u.row(prep,R.drawable.ic_breath,ACCENT,"Sit facing your phone","Propped upright, good light, chest in view",null);
        if(PhoneHost.LOCAL)u.row(prep,R.drawable.ic_link,ACCENT,"Home Wi-Fi","Check the watch connection",v->PhoneHost.openWatch(a));
        else u.row(prep,R.drawable.ic_laptop,ACCENT,"Home Wi-Fi","Mac awake",null);

        stage=new FrameLayout(a);stage.setBackground(u.round(CARD,22));stage.setClipToOutline(true);
        var frame=u.full(16);
        int height=a.getResources().getConfiguration().screenHeightDp;
        frame.height=u.dp(Math.max(220,Math.min(392,height-460)));
        content.addView(stage,frame);
        preview=new TextureView(a);stage.addView(preview);
        guide=new View(a);
        var stroke=u.round(Color.TRANSPARENT,16);stroke.setStroke(u.dp(2),ACCENT);
        guide.setBackground(stroke);stage.addView(guide);
        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            int width=Math.min(r-l,(b-t)*3/4),h=width*4/3;
            if(width<1||h<1||preview.getLayoutParams().width==width&&preview.getLayoutParams().height==h)return;
            preview.setLayoutParams(new FrameLayout.LayoutParams(width,h,Gravity.CENTER));
            guide.setLayoutParams(new FrameLayout.LayoutParams(width*7/10,h/2,Gravity.CENTER));
        });
        time=u.text("",28,INK,true);time.setGravity(Gravity.CENTER);
        time.setBackground(u.round(BG&0xffffff|0xe5000000,18));u.pad(time,18,7);
        var timer=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        timer.bottomMargin=u.dp(9);stage.addView(time,timer);
        progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        var bgTrack=u.round(LINE,4);
        var fgClip=new ClipDrawable(u.round(ACCENT,4),Gravity.START,ClipDrawable.HORIZONTAL);
        var layers=new LayerDrawable(new Drawable[]{bgTrack,fgClip});
        layers.setId(0,android.R.id.background);layers.setId(1,android.R.id.progress);
        progress.setProgressDrawable(layers);
        progress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        var plp=u.full(10);plp.height=u.dp(8);
        content.addView(progress,plp);

        notice=u.group(content,20);u.pad(notice,20,22);
        badge=u.image(R.drawable.ic_info,WARN,44);notice.addView(badge);
        headline=u.text("",21,INK,true);notice.addView(headline,u.full(16));
        explain=u.note(notice,"",9);
        feedback=u.text("",16,ACCENT,true);feedback.setGravity(Gravity.CENTER);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(feedback,u.full(12));
        caption=u.note(content,"",14);
        var dock=u.footerDock(root);
        primary=u.button("",true);secondary=u.button("",false);
        stopBtn=u.stopButton("Stop check",true);stopBtn.setVisibility(View.GONE);
        dock.addView(primary,u.full(0));dock.addView(secondary,u.full(8));dock.addView(stopBtn,u.full(8));
        a.setContentView(root);
    }
    void page(int step,String name,String heading,String message){
        phase.setText(name);title.setText(heading);hint.setText(message);
        for(int i=0;i<3;i++)bars[i].setBackground(u.round(i<step?ACCENT:LINE,3));
        prep.setVisibility(View.GONE);notice.setVisibility(View.GONE);
        stage.setVisibility(step==2||step==3?View.VISIBLE:View.GONE);
        time.setVisibility(View.GONE);progress.setVisibility(View.GONE);
        hint.setVisibility(message.isEmpty()?View.GONE:View.VISIBLE);
        feedback.setText("");caption("");
        scroll.scrollTo(0,0);
    }
    void caption(String text){caption.setText(text);caption.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);}
    void actions(String label,View.OnClickListener click,String other,View.OnClickListener alternative){
        primary.setText(label);primary.setOnClickListener(click);ready(click!=null);
        secondary.setText(other);secondary.setOnClickListener(alternative);
        secondary.setVisibility(alternative==null?View.GONE:View.VISIBLE);
        stopBtn.setVisibility(View.GONE);
    }
    void ready(boolean enabled){
        primary.setEnabled(enabled);primary.setAlpha(enabled?1f:.75f);
    }
    void info(int icon,int color,String line,String reason){
        notice.setVisibility(View.VISIBLE);badge.setImageResource(icon);badge.setColorFilter(color);
        headline.setText(line);explain.setText(reason);explain.setVisibility(reason.isEmpty()?View.GONE:View.VISIBLE);
    }
    void setup(View.OnClickListener all,View.OnClickListener silent){
        page(1,"1 of 3","Breathing check","");
        prep.setVisibility(View.VISIBLE);
        caption("Takes 2½ minutes. The mic starts only when you start the check. No photos, video or audio are saved.");
        actions("Set up camera + mic",all,"Use camera without mic",silent);
    }
    void framing(boolean mic,View.OnClickListener start,View.OnClickListener change){
        page(2,"2 of 3","Center your chest","");
        caption(mic?"The mic starts with the check.":"Microphone off");
        actions("Start breathing check",start,"Change setup",change);
        ready(false);feedback.setText("Opening camera…");
    }
    void connecting(View.OnClickListener cancel){
        page(3,"3 of 3",(PhoneHost.LOCAL?"Connecting to watch":"Connecting to Mac"),"Keep this screen open.");
        feedback.setText("Checking home Wi-Fi…");
        actions("Connecting…",null,"Cancel",cancel);
        stopBtn.setOnClickListener(cancel);
    }
    void capturing(boolean mic){
        phase.setText("3 of 3");title.setText("Breathe naturally");
        hint.setVisibility(View.VISIBLE);hint.setText("Stay still and keep this screen open.");
        time.setVisibility(View.VISIBLE);progress.setVisibility(View.VISIBLE);
        primary.setText("Recording on phone");
        secondary.setVisibility(View.GONE);
        stopBtn.setVisibility(View.VISIBLE);
        caption(mic?"Camera and mic on · No media saved":"Camera on · Microphone off");
    }
    void failed(String reason,String next,View.OnClickListener retry,View.OnClickListener change){
        page(0,"Stopped","Breathing check","Camera and microphone are off.");
        info(R.drawable.ic_info,WARN,reason,next);
        actions("Try again",retry,"Change setup",change);
        headline.announceForAccessibility(reason+". "+next);
    }
}
