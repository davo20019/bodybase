package dev.loor.pulse;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.content.res.ColorStateList;
import android.view.*;
import android.widget.*;

/** The BodyReadout look on a watch: a black face, lit digits, blue only for things you can tap. */
final class Look {
    static final int INK=0xffe8eff1,SOFT=0xffafbfc6,ACCENT=0xff9cc4f7,ON_ACCENT=0xff10202c,TINT=0xff263946,EDGE=0xff7a919d,
        GLASS=0xffa5d0d5,TRACK=0xff1d2b33,WARN=0xfff2c078,STOP=0xffffb4a8;

    static Typeface face(Activity a,boolean strong){
        return a.getResources().getFont(strong?R.font.atkinson_semibold:R.font.atkinson_regular);
    }
    static void pill(Button b,int fill,int ink,int radius){
        GradientDrawable shape=new GradientDrawable();shape.setColor(fill);shape.setCornerRadius(radius);
        if(fill==TINT)shape.setStroke(Math.max(2,Math.round(b.getResources().getDisplayMetrics().density)),EDGE);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff),shape,null));
        b.setTextColor(ink);b.setStateListAnimator(null);
    }
    /** A scrolling list that keeps clear of a round screen's edges. */
    static final class Menu {
        final ScrollView scroll;
        final LinearLayout list;
        private final Activity a;
        private final int width;
        Menu(Activity activity){
            a=activity;width=a.getResources().getDisplayMetrics().widthPixels;
            scroll=new ScrollView(a);scroll.setBackgroundColor(0xff000000);scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            list=new LinearLayout(a);list.setOrientation(LinearLayout.VERTICAL);
            int side=width*11/100;list.setPadding(side,width*13/100,side,width*22/100);scroll.addView(list);
            scroll.setFocusable(true);scroll.setFocusableInTouchMode(true);
        }
        void clear(){list.removeAllViews();scroll.scrollTo(0,0);scroll.requestFocus();}
        TextView text(String words,int color,float size,boolean strong){
            TextView t=new TextView(a);t.setText(words);t.setTextColor(color);t.setTypeface(face(a,strong));
            t.setGravity(Gravity.CENTER);t.setTextSize(0,width*size);t.setLineSpacing(0,1.12f);t.setIncludeFontPadding(false);
            var lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=lp.bottomMargin=width/45;list.addView(t,lp);return t;
        }
        TextView title(String words){return text(words,INK,.082f,true);}
        TextView body(String words){return text(words,SOFT,.064f,false);}
        TextView alert(String words){return text(words,WARN,.064f,true);}
        Button button(String words,boolean primary,Runnable run){
            Button b=new Button(a);b.setAllCaps(false);b.setText(words);b.setTypeface(face(a,true));
            b.setTextSize(0,width*.07f);b.setPadding(width/20,width/40,width/20,width/40);
            b.setMinHeight(0);b.setMinimumHeight(width*21/100);
            pill(b,primary?ACCENT:TINT,primary?ON_ACCENT:INK,width);
            var lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=width/40;list.addView(b,lp);
            b.setOnClickListener(v->run.run());return b;
        }
    }
}
