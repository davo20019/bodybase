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
    static final int BG=0xff09121e,CARD=0xff142233,LINE=0xff253547,INK=0xfff0f6fa,
        SOFT=0xffaebed1,MINT=0xff91edd5,BLUE=0xff93caff,SUN=0xffffbb91,LILAC=0xffc1afff;
    final Activity a;
    NightUi(Activity activity){a=activity;}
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
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x385297a0),round(color,r),round(Color.WHITE,r)));
    }
    void insets(View root){
        a.getWindow().setDecorFitsSystemWindows(false);
        a.getWindow().setNavigationBarContrastEnforced(false);
        a.getWindow().setStatusBarColor(Color.TRANSPARENT);
        a.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,ins)->{
            Insets i=ins.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            v.setPadding(i.left,i.top,i.right,i.bottom);return WindowInsets.CONSUMED;
        });
    }
    TextView text(String label,int sp,int color,boolean medium){
        TextView t=new TextView(a);t.setText(label);t.setTextSize(sp);t.setTextColor(color);
        t.setTypeface(Typeface.create(medium?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        t.setIncludeFontPadding(false);t.setLineSpacing(dp(1),1);return t;
    }
    void set(TextView t,String s){if(!android.text.TextUtils.equals(t.getText(),s))t.setText(s);}
    TextView note(LinearLayout parent,String label,int top){
        TextView t=text(label,14,SOFT,false);t.setLineSpacing(dp(3),1);parent.addView(t,full(top));return t;
    }
    TextView heading(LinearLayout l,String s,boolean big){
        TextView t=text(s,big?29:17,INK,true);t.setLetterSpacing(big?-.025f:0f);
        t.setAccessibilityHeading(true);l.addView(t,full(big?14:24));return t;
    }
    ImageView image(int res,int color,int side){
        ImageView i=new ImageView(a);i.setImageResource(res);i.setColorFilter(color);
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        i.setLayoutParams(size(dp(side),dp(side)));return i;
    }
    Drawable icon(int id,int color,int side){
        Drawable d=a.getDrawable(id).mutate();d.setTint(color);d.setBounds(0,0,dp(side),dp(side));return d;
    }
    TextView button(String s,int icon,boolean primary){
        int color=primary?BG:MINT;
        TextView b=text(s,primary?17:15,color,true);b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(primary?57:48));ripple(b,primary?MINT:0xff19363d,18);
        pad(b,16,10);b.setCompoundDrawablePadding(dp(9));
        if(icon!=0)b.setCompoundDrawables(icon(icon,color,21),null,null,null);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName(Button.class.getName());
            }
        });
        return b;
    }
    LinearLayout group(LinearLayout parent,int top){
        LinearLayout l=stack(false);l.setBackground(round(CARD,22));l.setClipToOutline(true);
        parent.addView(l,full(top));return l;
    }
    View divider(LinearLayout l){
        View v=new View(a);v.setBackgroundColor(LINE);
        var lp=size(-1,1);lp.leftMargin=dp(65);l.addView(v,lp);return v;
    }
    final class Row extends LinearLayout {
        final TextView name,detail,value;
        final ImageView arrow;
        final View separator;
        Row(LinearLayout parent,int glyph,int color,String title,String sub,boolean link){
            super(a);setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);
            separator=parent.getChildCount()>0?divider(parent):null;
            pad(this,15,14);setMinimumHeight(dp(66));
            ImageView badge=image(glyph,color,38);pad(badge,8,8);
            badge.setBackground(round((0x00ffffff&color)|0x19000000,13));addView(badge);
            LinearLayout labels=stack(false);
            name=text(title,16,INK,true);labels.addView(name,full(0));
            detail=text(sub,13,SOFT,false);detail.setLineSpacing(dp(2),1);
            detail.setVisibility(sub.isEmpty()?GONE:VISIBLE);labels.addView(detail,full(4));
            var lp=size(0,-2);lp.weight=1;lp.leftMargin=dp(12);lp.rightMargin=dp(5);addView(labels,lp);
            value=text("",14,color,true);
            var config=getResources().getConfiguration();
            if(config.fontScale>1.25f||config.screenWidthDp<350){
                labels.addView(value,full(0));
            }else{value.setGravity(Gravity.END);value.setMaxWidth(dp(110));addView(value);}
            value.setVisibility(GONE);
            arrow=image(R.drawable.ic_chevron,0xff8295ae,18);
            if(link){addView(arrow);ripple(this,Color.TRANSPARENT,8);}
            parent.addView(this,full(0));
        }
        void show(boolean on){setVisibility(on?VISIBLE:GONE);if(separator!=null)separator.setVisibility(on?VISIBLE:GONE);}
        void subtitle(String v){set(detail,v);detail.setVisibility(v.isEmpty()?GONE:VISIBLE);}
        void state(String label,int color){value.setVisibility(VISIBLE);set(value,label);value.setTextColor(color);}
        void lock(boolean on){setEnabled(!on);setAlpha(on?.55f:1f);}
    }
    Row row(LinearLayout l,int id,int color,String title,String sub,View.OnClickListener click){
        Row r=new Row(l,id,color,title,sub,click!=null);
        if(click!=null)r.setOnClickListener(click);return r;
    }
    void choose(String title,String[] choices,String[] hints,int selected,IntConsumer accept,String... explanation){
        Dialog d=new Dialog(a);d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView sc=new ScrollView(a);LinearLayout content=stack(false);pad(content,20,18);sc.addView(content);
        content.addView(text(title,22,INK,true),full(4));
        if(explanation.length>0)note(content,explanation[0],10);
        for(int i=0;i<choices.length;i++){
            int j=i;LinearLayout item=stack(true);pad(item,14,14);ripple(item,i==selected?0xff1b3a41:CARD,16);
            var words=stack(false);words.addView(text(choices[i],16,i==selected?MINT:INK,true),full(0));
            if(hints!=null)words.addView(text(hints[i],14,SOFT,false),full(4));
            item.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            if(i==selected)item.addView(image(R.drawable.ic_checked,MINT,22));
            item.setSelected(i==selected);item.setOnClickListener(v->{d.dismiss();accept.accept(j);});content.addView(item,full(12));
        }
        TextView cancel=button("Cancel",0,false);cancel.setOnClickListener(v->d.dismiss());content.addView(cancel,full(14));
        d.setContentView(sc);Window w=d.getWindow();w.setBackgroundDrawable(round(BG,26));w.setDimAmount(.65f);
        w.setGravity(Gravity.BOTTOM);d.show();w.setLayout(-1,-2);
    }
}
