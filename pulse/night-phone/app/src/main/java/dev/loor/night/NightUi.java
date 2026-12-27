package dev.loor.night;

import android.app.*;
import android.content.res.ColorStateList;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.os.Build;
import java.util.function.IntConsumer;

final class NightUi {
    // One palette for the phone's current light or dark theme, read from brand/res and values-night.
    // Blue is only for things you can tap. Amber needs attention. Red stops something.
    static int BG,CARD,LINE,EDGE,INK,SOFT,ACCENT,ON_ACCENT,TINT,WARN,STOP,ON_STOP,GLASS,GLASS_EDGE,SEGMENT,GLASS_INK;
    static final int TITLE=30,SECTION=20,BODY=17,SMALL=15;
    final Activity a;
    private final Typeface regular,semibold;
    NightUi(Activity activity){
        a=activity;
        BG=a.getColor(R.color.page);CARD=a.getColor(R.color.card);LINE=a.getColor(R.color.line);EDGE=a.getColor(R.color.edge);
        INK=a.getColor(R.color.ink);SOFT=a.getColor(R.color.soft);
        ACCENT=a.getColor(R.color.accent);ON_ACCENT=a.getColor(R.color.on_accent);TINT=a.getColor(R.color.tint);
        WARN=a.getColor(R.color.warn);STOP=a.getColor(R.color.stop);ON_STOP=a.getColor(R.color.on_stop);
        GLASS=a.getColor(R.color.glass);GLASS_EDGE=a.getColor(R.color.glass_edge);
        SEGMENT=a.getColor(R.color.segment);GLASS_INK=a.getColor(R.color.glass_ink);
        regular=a.getResources().getFont(R.font.atkinson_regular);
        semibold=a.getResources().getFont(R.font.atkinson_semibold);
    }
    Typeface face(boolean strong){return strong?semibold:regular;}
    TextView back(LinearLayout parent){
        var v=text("Back",BODY,ACCENT,true);v.setGravity(Gravity.CENTER_VERTICAL);v.setMinHeight(dp(48));
        v.setCompoundDrawables(icon(R.drawable.ic_back,ACCENT,22),null,null,null);v.setCompoundDrawablePadding(dp(6));
        ripple(v,Color.TRANSPARENT,24);v.setPadding(0,0,dp(16),0);parent.addView(v,size(-2,-2));
        v.setOnClickListener(x->a.finish());return v;
    }
    /** The glass display, for readings only. */
    LinearLayout glass(LinearLayout parent,int top){
        var v=stack(false);var g=round(GLASS,16);g.setStroke(dp(2),GLASS_EDGE);v.setBackground(g);
        v.setClipToOutline(true);parent.addView(v,full(top));return v;
    }
    dev.loor.brand.Digits digits(int height,int color){return new dev.loor.brand.Digits(a,color,dp(height));}
    static boolean dark(){return Color.luminance(BG)<.5f;}
    int dp(int n){return Math.round(n*a.getResources().getDisplayMetrics().density);}
    LinearLayout stack(boolean horizontal){
        LinearLayout v=new LinearLayout(a);v.setOrientation(horizontal?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(horizontal)v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    LinearLayout.LayoutParams size(int w,int h){return new LinearLayout.LayoutParams(w,h);}
    LinearLayout.LayoutParams full(int top){var lp=size(-1,-2);lp.topMargin=dp(top);return lp;}
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    GradientDrawable round(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;
    }
    void ripple(View v,int color,int r){
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(ACCENT&0xffffff|0x30000000),round(color,r),round(Color.WHITE,r)));
    }
    void insets(View root){
        a.getWindow().setDecorFitsSystemWindows(false);
        a.getWindow().setNavigationBarContrastEnforced(false);
        a.getWindow().setStatusBarColor(Color.TRANSPARENT);
        a.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        root.setBackgroundColor(BG);
        int bars=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        a.getWindow().getDecorView().getWindowInsetsController().setSystemBarsAppearance(
            dark()?0:bars,bars);
        root.setOnApplyWindowInsetsListener((v,ins)->{
            Insets i=ins.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            v.setPadding(i.left,i.top,i.right,i.bottom);return WindowInsets.CONSUMED;
        });
    }
    TextView text(String label,int sp,int color,boolean medium){
        TextView t=new TextView(a);t.setText(label);t.setTextSize(sp);t.setTextColor(color);
        t.setTypeface(face(medium));t.setIncludeFontPadding(false);t.setLineSpacing(0,1.2f);return t;
    }
    void set(TextView t,String s){if(!android.text.TextUtils.equals(t.getText(),s))t.setText(s);}
    TextView note(LinearLayout parent,String label,int top){
        TextView t=text(label,SMALL+1,SOFT,false);t.setLineSpacing(0,1.35f);parent.addView(t,full(top));return t;
    }
    TextView heading(LinearLayout l,String s,boolean big){
        TextView t=text(s,big?TITLE:SECTION,INK,true);t.setLetterSpacing(big?-.02f:0f);
        t.setAccessibilityHeading(true);l.addView(t,full(big?14:30));return t;
    }
    ImageView image(int res,int color,int side){
        ImageView i=new ImageView(a);i.setImageResource(res);i.setColorFilter(color);
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        i.setLayoutParams(size(dp(side),dp(side)));return i;
    }
    Drawable icon(int id,int color,int side){
        Drawable d=a.getDrawable(id).mutate();d.setTint(color);d.setBounds(0,0,dp(side),dp(side));return d;
    }
    TextView button(String s,boolean primary){
        int color=primary?ON_ACCENT:ACCENT;
        TextView b=text(s,primary?18:BODY,color,true);b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(primary?60:52));ripple(b,primary?ACCENT:TINT,30);
        if(!primary)outline(b,30);
        pad(b,16,10);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName(Button.class.getName());
            }
        });
        return b;
    }
    /** An edge of at least 3:1, so a pale button or field is easy to find. */
    void outline(View v,int radius){
        var g=round(Color.TRANSPARENT,radius);g.setStroke(Math.max(1,dp(3)/2),EDGE);v.setForeground(g);
    }
    private static final class Knob extends Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int side,on,off;
        private boolean lit;
        Knob(int side,int on,int off){this.side=side;this.on=on;this.off=off;}
        @Override public void draw(Canvas c){
            paint.setColor(lit?ON_ACCENT:SOFT);c.drawCircle(getBounds().exactCenterX(),getBounds().exactCenterY(),lit?on:off,paint);
        }
        @Override public boolean isStateful(){return true;}
        @Override protected boolean onStateChange(int[] state){
            boolean now=false;for(int x:state)if(x==android.R.attr.state_checked)now=true;
            if(now==lit)return false;
            lit=now;invalidateSelf();return true;
        }
        @Override public int getIntrinsicWidth(){return side;}
        @Override public int getIntrinsicHeight(){return side;}
        @Override public void setAlpha(int a){paint.setAlpha(a);}
        @Override public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
    /** Off is an empty outline, on is filled. The state never depends on color alone. */
    Switch toggle(){
        Switch v=new Switch(a);int[] on={android.R.attr.state_checked},off={};
        var track=new StateListDrawable();var empty=round(CARD,16);empty.setStroke(dp(2),SOFT);
        var full=round(ACCENT,16);
        for(var g:new GradientDrawable[]{empty,full})g.setSize(dp(54),dp(32));
        track.addState(on,full);track.addState(off,empty);
        var thumb=new Knob(dp(32),dp(11),dp(8));
        v.setTrackTintList(null);v.setThumbTintList(null);v.setTrackDrawable(track);v.setThumbDrawable(thumb);
        v.setSwitchMinWidth(dp(54));v.setBackground(null);return v;
    }
    LinearLayout group(LinearLayout parent,int top){
        LinearLayout l=stack(false);l.setBackground(round(CARD,18));l.setClipToOutline(true);
        parent.addView(l,full(top));return l;
    }
    View divider(LinearLayout l){
        View v=new View(a);v.setBackgroundColor(LINE);
        var lp=size(-1,1);lp.leftMargin=dp(16);l.addView(v,lp);return v;
    }
    final class Row extends LinearLayout {
        final TextView name,detail,value;
        final ImageView arrow;
        final View separator;
        Row(LinearLayout parent,int glyph,int color,String title,String sub,boolean link){
            super(a);setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);
            separator=parent.getChildCount()>0?divider(parent):null;
            pad(this,16,14);setMinimumHeight(dp(68));
            ImageView badge=image(glyph,INK,26);addView(badge);
            LinearLayout labels=stack(false);
            name=text(title,BODY,INK,true);labels.addView(name,full(0));
            detail=text(sub,SMALL,SOFT,false);detail.setLineSpacing(0,1.25f);
            detail.setVisibility(sub.isEmpty()?GONE:VISIBLE);labels.addView(detail,full(4));
            var lp=size(0,-2);lp.weight=1;lp.leftMargin=dp(16);lp.rightMargin=dp(8);addView(labels,lp);
            value=text("",SMALL,color,true);
            var config=getResources().getConfiguration();
            if(config.fontScale>1.25f||config.screenWidthDp<350){
                labels.addView(value,full(0));
            }else{value.setGravity(Gravity.END);value.setMaxWidth(dp(110));addView(value);}
            value.setVisibility(GONE);
            arrow=image(R.drawable.ic_chevron,SOFT,20);
            if(link){addView(arrow);ripple(this,Color.TRANSPARENT,8);}
            parent.addView(this,full(0));
        }
        void show(boolean on){setVisibility(on?VISIBLE:GONE);if(separator!=null)separator.setVisibility(on?VISIBLE:GONE);}
        void subtitle(String v){set(detail,v);detail.setVisibility(v.isEmpty()?GONE:VISIBLE);}
        void state(String label,int color){value.setVisibility(VISIBLE);set(value,label);value.setTextColor(color);}
        void lock(boolean on){setEnabled(!on);setAlpha(on?.75f:1f);}
    }
    Row row(LinearLayout l,int id,int color,String title,String sub,View.OnClickListener click){
        Row r=new Row(l,id,color,title,sub,click!=null);
        if(click!=null)r.setOnClickListener(click);return r;
    }
    void choose(String title,String[] choices,String[] hints,int selected,IntConsumer accept,String... explanation){
        Dialog d=new Dialog(a);d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView sc=new ScrollView(a);LinearLayout content=stack(false);pad(content,20,18);sc.addView(content);
        content.addView(text(title,24,INK,true),full(4));
        if(explanation.length>0)note(content,explanation[0],10);
        for(int i=0;i<choices.length;i++){
            int j=i;LinearLayout item=stack(true);pad(item,14,14);ripple(item,i==selected?TINT:CARD,16);
            var words=stack(false);words.addView(text(choices[i],BODY,INK,true),full(0));
            if(hints!=null)words.addView(text(hints[i],SMALL,SOFT,false),full(4));
            item.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            if(i==selected)item.addView(image(R.drawable.ic_checked,ACCENT,22));
            item.setSelected(i==selected);item.setOnClickListener(v->{d.dismiss();accept.accept(j);});content.addView(item,full(12));
        }
        TextView cancel=button("Cancel",false);cancel.setOnClickListener(v->d.dismiss());content.addView(cancel,full(14));
        d.setContentView(sc);Window w=d.getWindow();w.setBackgroundDrawable(round(BG,26));w.setDimAmount(.65f);
        w.setGravity(Gravity.BOTTOM);d.show();w.setLayout(-1,-2);
    }
}
