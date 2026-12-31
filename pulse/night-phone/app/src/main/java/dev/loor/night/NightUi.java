package dev.loor.night;

import android.app.*;
import android.content.res.ColorStateList;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.SpannableString;
import android.text.style.ImageSpan;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import android.os.Build;
import java.util.function.IntConsumer;

final class NightUi {
    // One palette for the phone's current light or dark theme, read from brand/res and values-night.
    // Blue is only for things you can tap. Amber needs attention. Red stops something.
    static int BG,CARD,LINE,EDGE,INK,SOFT,ACCENT,ON_ACCENT,TINT,WARN,STOP,ON_STOP,GLASS,GLASS_EDGE,SEGMENT,GLASS_INK;
    static final int TITLE=28,SECTION=20,BODY=17,SMALL=15;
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
    /** Enough width, at this text size, to put things side by side. Otherwise every strip stacks into rows. */
    boolean roomy(){
        var c=a.getResources().getConfiguration();
        return c.fontScale<=1.25f&&c.screenWidthDp>=350;
    }
    /** A 48dp icon with a spoken name. */
    ImageView iconButton(int res,int color,String label,Runnable action){
        var v=image(res,color,48);pad(v,12,12);
        ripple(v,Color.TRANSPARENT,24);asButton(v);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);v.setContentDescription(label);
        if(action!=null)v.setOnClickListener(x->action.run());
        return v;
    }
    /** Back, the screen's name and at most one line of controls. Child 0 is Back and child 1 is the title. */
    LinearLayout topBar(LinearLayout root,String title,View trailing,Runnable onBack){
        var bar=stack(true);bar.setPadding(dp(8),dp(4),dp(12),dp(4));
        bar.addView(iconButton(R.drawable.ic_back,ACCENT,"Back",onBack==null?a::finish:onBack));
        var name=text(title,SECTION,INK,true);name.setLetterSpacing(-.01f);name.setAccessibilityHeading(true);
        name.setMaxLines(2);name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        var lp=size(0,-2);lp.weight=1;lp.leftMargin=dp(4);lp.rightMargin=dp(8);bar.addView(name,lp);
        if(trailing!=null)bar.addView(trailing);
        root.addView(bar,full(0));
        hairline(root);
        if(!title.isEmpty())a.setTitle(title);
        return bar;
    }
    /** Several bar controls side by side. */
    LinearLayout beside(View... views){
        var line=stack(true);for(View v:views)line.addView(v);return line;
    }
    /** What a More menu offers right now. Anything running keeps its own visible Stop. */
    static final class Menu {
        private final java.util.ArrayList<String> labels=new java.util.ArrayList<>(),hints=new java.util.ArrayList<>();
        private final java.util.ArrayList<Runnable> actions=new java.util.ArrayList<>();
        void add(String label,String hint,Runnable action){labels.add(label);hints.add(hint);actions.add(action);}
    }
    /** Rare actions, listed when opened so they always match the current state. */
    ImageView overflow(String title,java.util.function.Consumer<Menu> fill){
        return iconButton(R.drawable.ic_more,ACCENT,"More options",()->{
            var menu=new Menu();fill.accept(menu);
            if(!menu.labels.isEmpty())choose(title,menu.labels.toArray(new String[0]),menu.hints.toArray(new String[0]),-1,
                i->menu.actions.get(i).run());
        });
    }
    /** Pinned bottom dock with a subtle top hairline separator. */
    LinearLayout footerDock(LinearLayout root){
        hairline(root);
        var dock=stack(false);dock.setBackgroundColor(BG);
        dock.setPadding(dp(20),dp(8),dp(20),dp(8));
        root.addView(dock,full(0));return dock;
    }
    View hairline(LinearLayout parent){
        View v=new View(a);v.setBackgroundColor(LINE);
        parent.addView(v,size(-1,Math.max(1,dp(1))));return v;
    }
    /** The glass display, for readings only. */
    LinearLayout glass(LinearLayout parent,int top){
        var v=stack(false);
        var outer=round(GLASS,18);outer.setStroke(dp(2),GLASS_EDGE);
        var inner=round(Color.TRANSPARENT,16);
        inner.setStroke(Math.max(1,dp(1)),dark()?0x26ffffff:0x55ffffff);
        var layers=new LayerDrawable(new Drawable[]{outer,inner});
        layers.setLayerInset(1,dp(2),dp(2),dp(2),dp(2));
        v.setBackground(layers);
        v.setClipToOutline(true);parent.addView(v,full(top));return v;
    }
    /** The latest value on the display, with what it was and when beside it, or below it for large text. */
    LinearLayout readout(LinearLayout parent,int top,String value,String unit,String label,String when){
        boolean across=roomy();
        var glass=glass(parent,top);pad(glass,16,12);
        var line=stack(across);glass.addView(line,full(0));
        var reading=stack(true);
        var digits=digits(48,SEGMENT);digits.set(value);reading.addView(digits,size(-2,-2));
        if(!unit.isEmpty()){
            var u=size(-2,-2);u.leftMargin=dp(8);u.gravity=Gravity.BOTTOM;reading.addView(text(unit,SMALL,GLASS_INK,true),u);
        }
        line.addView(reading,size(-2,-2));
        var words=stack(false);
        var beside=across?new LinearLayout.LayoutParams(0,-2,1):full(10);
        if(across)beside.leftMargin=dp(14);
        line.addView(words,beside);
        if(!label.isEmpty())words.addView(text(label,BODY,GLASS_INK,true),full(0));
        words.addView(text(when,SMALL,GLASS_INK,false),full(label.isEmpty()?0:3));
        if(across)for(int i=0;i<words.getChildCount();i++)((TextView)words.getChildAt(i)).setGravity(Gravity.END);
        glass.setFocusable(true);return glass;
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
    GradientDrawable round(int color,int radius,int strokeColor,int strokePx){
        GradientDrawable g=round(color,radius);
        if(strokePx>0)g.setStroke(strokePx,strokeColor);
        return g;
    }
    void ripple(View v,int color,int r){ripple(v,color,r,ACCENT);}
    void ripple(View v,int color,int r,int tint){
        int press=(tint&0xffffff)|(dark()?0x33000000:0x24000000);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(press),round(color,r),round(Color.WHITE,r)));
    }
    void rippleCard(View v,int fill,int r,int borderColor,int borderPx,int tint){
        int press=(tint&0xffffff)|(dark()?0x33000000:0x24000000);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(press),round(fill,r,borderColor,borderPx),round(Color.WHITE,r)));
    }
    void insets(View root){insets(a.getWindow(),root);}
    void insets(Window window,View root){
        window.setDecorFitsSystemWindows(false);
        window.setNavigationBarContrastEnforced(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        root.setBackgroundColor(BG);
        int bars=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        window.getDecorView().getWindowInsetsController().setSystemBarsAppearance(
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
    /** A note that starts empty takes no space until it has something to say. */
    TextView note(LinearLayout parent,String label,int top){
        TextView t=label.isEmpty()?new Filled(a):new TextView(a);
        t.setText(label);t.setTextSize(SMALL+1);t.setTextColor(SOFT);t.setTypeface(face(false));
        t.setIncludeFontPadding(false);t.setLineSpacing(0,1.35f);parent.addView(t,full(top));return t;
    }
    private static final class Filled extends TextView {
        Filled(Context c){super(c);}
        @Override protected void onTextChanged(CharSequence now,int start,int before,int after){
            super.onTextChanged(now,start,before,after);setVisibility(now.length()==0?GONE:VISIBLE);
        }
    }
    /** The same, spoken when it changes. */
    TextView live(LinearLayout parent,int top){
        TextView t=note(parent,"",top);
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);return t;
    }
    /**
     * One row of equal choices, for the parts of a screen or ranges such as 7d, 30d and 90d.
     * Long labels stack when there is no room. The result selects a tab without reporting it as a tap.
     */
    IntConsumer tabs(LinearLayout parent,int top,String[] labels,int selected,IntConsumer onPick){
        int longest=0;for(String s:labels)longest=Math.max(longest,s.length());
        boolean across=roomy()||longest<=4;
        var line=stack(across);
        var cells=new TextView[labels.length];
        int[] chosen={selected};
        Runnable styleAll=()->{
            for(int i=0;i<cells.length;i++){
                boolean on=i==chosen[0];
                cells[i].setSelected(on);cells[i].setTextColor(on?INK:SOFT);
                rippleCard(cells[i],on?TINT:CARD,14,on?ACCENT:LINE,on?Math.max(2,dp(3)/2):Math.max(1,dp(1)),ACCENT);
            }
        };
        for(int i=0;i<labels.length;i++){
            int index=i;
            var cell=text(labels[i],SMALL+1,SOFT,true);cells[i]=cell;
            cell.setGravity(Gravity.CENTER);cell.setMinHeight(dp(48));pad(cell,6,8);
            asButton(cell);
            cell.setOnClickListener(v->{chosen[0]=index;styleAll.run();onPick.accept(index);});
            var lp=across?size(0,-1):full(i==0?0:6);
            if(across){lp.weight=1;if(i>0)lp.leftMargin=dp(6);}
            line.addView(cell,lp);
        }
        styleAll.run();
        parent.addView(line,full(top));
        return i->{chosen[0]=i;styleAll.run();};
    }
    /** Extra facts behind one line. Returns where they go. */
    LinearLayout fold(LinearLayout parent,int top,String label,boolean open,java.util.function.Consumer<Boolean> changed){
        var head=text(label,SMALL+1,ACCENT,true);head.setGravity(Gravity.CENTER_VERTICAL);head.setMinHeight(dp(48));
        head.setCompoundDrawablePadding(dp(8));ripple(head,Color.TRANSPARENT,12);asButton(head);
        var content=stack(false);
        boolean[] shown={open};
        Runnable style=()->{
            content.setVisibility(shown[0]?View.VISIBLE:View.GONE);
            head.setCompoundDrawables(icon(shown[0]?R.drawable.ic_down:R.drawable.ic_chevron,ACCENT,18),null,null,null);
            head.setStateDescription(shown[0]?"Expanded":"Collapsed");
        };
        head.setOnClickListener(v->{shown[0]=!shown[0];style.run();if(changed!=null)changed.accept(shown[0]);});
        style.run();
        parent.addView(head,full(top));parent.addView(content,full(0));return content;
    }
    /** An "i" for details most people need once. */
    ImageView info(String title,String message){
        return iconButton(R.drawable.ic_info,ACCENT,"About "+title,()->{
            var dialog=new AlertDialog.Builder(a).setTitle(title).setMessage(message).setPositiveButton("Done",null).create();
            if((a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0)
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        });
    }
    TextView heading(LinearLayout l,String s,boolean big){
        TextView t=text(s,big?TITLE:SECTION,INK,true);t.setLetterSpacing(big?-.02f:-.01f);
        t.setAccessibilityHeading(true);l.addView(t,full(big?10:l.getChildCount()==0?8:14));return t;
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
        b.setMinHeight(dp(primary?52:48));
        if(primary){
            ripple(b,ACCENT,16,ON_ACCENT);
        }else{
            rippleCard(b,CARD,16,EDGE,Math.max(1,dp(3)/2),ACCENT);
        }
        pad(b,16,10);
        asButton(b);
        return b;
    }
    TextView button(String s,int iconRes,boolean primary){
        TextView b=button(s,primary);
        int color=primary?ON_ACCENT:ACCENT;
        SpannableString label=new SpannableString("   "+s);
        label.setSpan(new ImageSpan(icon(iconRes,color,20),ImageSpan.ALIGN_CENTER),0,1,0);
        b.setText(label);b.setContentDescription(s);
        return b;
    }
    /** Semantic stop or destructive button. Solid for active stops, outlined for destructive actions. */
    TextView stopButton(String s,boolean solid){
        int color=solid?ON_STOP:STOP;
        TextView b=text(s,solid?18:BODY,color,true);b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(solid?52:48));
        if(solid){
            ripple(b,STOP,16,ON_STOP);
        }else{
            rippleCard(b,CARD,16,STOP,Math.max(1,dp(3)/2),STOP);
        }
        pad(b,16,10);
        asButton(b);
        return b;
    }
    /** Styled single-line or multi-line input field matching BodyReadout cards. */
    EditText field(String hint){
        EditText e=new EditText(a);
        e.setHint(hint);e.setHintTextColor(SOFT);e.setTextColor(INK);
        e.setTextSize(BODY);e.setTypeface(face(false));
        e.setMinHeight(dp(52));
        e.setBackground(round(CARD,14,EDGE,Math.max(1,dp(3)/2)));
        pad(e,14,12);
        e.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return e;
    }
    /** Compact pill badge with guaranteed AA contrast on its surface. */
    TextView badge(String label,int color){
        TextView pill=text(label,14,color,true);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        styleBadge(pill,label,color);
        return pill;
    }
    void styleBadge(TextView pill,String label,int color){
        if(label==null||label.isEmpty()){pill.setVisibility(View.GONE);return;}
        pill.setVisibility(View.VISIBLE);
        set(pill,label);
        pill.setTextColor(color);
        pad(pill,10,4);
        if(color==ACCENT){
            pill.setBackground(round(TINT,12));
        }else if(color==WARN||color==STOP){
            pill.setBackground(round(CARD,12,color,Math.max(1,dp(1))));
        }else{
            pill.setBackground(round(BG,12,LINE,Math.max(1,dp(1))));
        }
    }
    void asButton(View b){
        b.setFocusable(true);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName(Button.class.getName());
            }
        });
    }
    /** Stack controls before their labels would wrap on narrow screens or at large font sizes. */
    LinearLayout actionLine(LinearLayout parent,int top,int minWidth){
        var config=a.getResources().getConfiguration();
        boolean across=config.screenWidthDp>=minWidth*Math.max(1,config.fontScale);
        var line=stack(across);parent.addView(line,full(top));return line;
    }
    TextView shortcut(LinearLayout line,int glyph,String label,int tint,boolean navigation,View.OnClickListener click){
        boolean across=line.getOrientation()==LinearLayout.HORIZONTAL;
        var config=a.getResources().getConfiguration();
        boolean above=across&&config.screenWidthDp<(navigation?350:390)*config.fontScale;
        var button=stack(!above);
        button.setGravity(above?Gravity.CENTER:Gravity.CENTER_VERTICAL);
        pad(button,above?6:12,above?11:9);
        button.setMinimumHeight(dp(above?80:56));
        var badge=image(glyph,tint,22);
        int bg=navigation?TINT:Color.argb(dark()?42:24,Color.red(tint),Color.green(tint),Color.blue(tint));
        badge.setBackground(round(bg,12));pad(badge,7,7);
        badge.setLayoutParams(size(dp(36),dp(36)));
        button.addView(badge);
        var name=text(label,navigation&&above?15:16,navigation?ACCENT:INK,true);
        var words=above?full(7):size(0,-2);
        if(above)name.setGravity(Gravity.CENTER);
        else{words.leftMargin=dp(10);words.weight=1;}
        button.addView(name,words);
        rippleCard(button,CARD,16,LINE,Math.max(1,dp(1)),tint);asButton(button);button.setOnClickListener(click);
        int gap=line.getChildCount()==0?0:10;
        var spec=across?size(0,-1):full(gap);
        if(across){spec.weight=1;spec.leftMargin=dp(gap);}
        line.addView(button,spec);
        return name;
    }
    /** Four or so everyday actions in one row, icon over a one-word label. The spoken name says the whole thing. */
    LinearLayout quick(LinearLayout line,int glyph,String label,String spoken,int tint,Runnable click){
        boolean across=line.getOrientation()==LinearLayout.HORIZONTAL;
        var button=stack(!across);button.setGravity(across?Gravity.CENTER:Gravity.CENTER_VERTICAL);
        pad(button,across?2:12,across?10:9);button.setMinimumHeight(dp(across?84:56));
        var badge=image(glyph,tint,36);pad(badge,7,7);
        badge.setBackground(round(Color.argb(dark()?42:24,Color.red(tint),Color.green(tint),Color.blue(tint)),12));
        button.addView(badge);
        var name=text(label,across?14:16,INK,true);
        var words=across?full(8):size(0,-2);
        if(across){name.setGravity(Gravity.CENTER);name.setMaxLines(1);}else{words.leftMargin=dp(10);words.weight=1;}
        button.addView(name,words);
        rippleCard(button,CARD,16,LINE,Math.max(1,dp(1)),tint);asButton(button);
        button.setContentDescription(spoken);button.setOnClickListener(v->click.run());
        var spec=across?size(0,-1):full(line.getChildCount()==0?0:6);
        if(across){spec.weight=1;if(line.getChildCount()>0)spec.leftMargin=dp(8);}
        line.addView(button,spec);return button;
    }
    /** Responsive 2-column (or 1-column on large text) selectable choice pills. */
    LinearLayout choicePills(LinearLayout parent,int top,String[] labels,int selected,IntConsumer onPick){
        var config=a.getResources().getConfiguration();
        int cols=config.fontScale>1.25f||config.screenWidthDp<340?1:2;
        var wrap=stack(false);
        var cells=new LinearLayout[labels.length];
        var checks=new ImageView[labels.length];
        int[] chosen={selected};
        Runnable styleAll=()->{
            for(int i=0;i<labels.length;i++){
                boolean on=i==chosen[0];
                cells[i].setSelected(on);
                rippleCard(cells[i],on?TINT:CARD,14,on?ACCENT:LINE,on?Math.max(2,dp(3)/2):Math.max(1,dp(1)),ACCENT);
                checks[i].setVisibility(on?View.VISIBLE:View.GONE);
            }
        };
        for(int i=0;i<labels.length;i+=cols){
            var row=stack(cols>1);
            for(int j=0;j<cols&&i+j<labels.length;j++){
                int idx=i+j;
                var cell=stack(true);cell.setMinimumHeight(dp(48));pad(cell,12,9);
                var word=text(labels[idx],SMALL+1,INK,true);
                cell.addView(word,new LinearLayout.LayoutParams(0,-2,1));
                var check=image(R.drawable.ic_checked,ACCENT,18);
                var clp=size(dp(18),dp(18));clp.leftMargin=dp(6);
                cell.addView(check,clp);
                asButton(cell);
                cell.setOnClickListener(v->{chosen[0]=idx;styleAll.run();onPick.accept(idx);});
                cells[idx]=cell;checks[idx]=check;
                var lp=cols>1?size(0,-1):full(idx==0?0:6);
                if(cols>1){lp.weight=1;if(j>0)lp.leftMargin=dp(8);}
                row.addView(cell,lp);
            }
            if(cols>1&&i+1>=labels.length){
                var pad=new View(a);var lp=size(0,1);lp.weight=1;lp.leftMargin=dp(8);row.addView(pad,lp);
            }
            wrap.addView(row,full(i==0?0:6));
        }
        styleAll.run();
        parent.addView(wrap,full(top));
        return wrap;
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
    Switch toggleRow(LinearLayout group,int glyph,String title,String sub,boolean checked,CompoundButton.OnCheckedChangeListener change){
        var r=row(group,glyph,ACCENT,title,sub,null);
        var sw=toggle();sw.setContentDescription(title);sw.setChecked(checked);
        r.addView(sw);ripple(r,Color.TRANSPARENT,8);r.setOnClickListener(x->sw.toggle());
        if(change!=null)sw.setOnCheckedChangeListener(change);
        return sw;
    }
    LinearLayout group(LinearLayout parent,int top){
        LinearLayout l=stack(false);
        l.setBackground(round(CARD,18,LINE,Math.max(1,dp(1))));
        l.setClipToOutline(true);
        parent.addView(l,full(Math.min(top,10)));return l;
    }
    View divider(LinearLayout l){return divider(l,16);}
    View divider(LinearLayout l,int insetDp){
        View v=new View(a);v.setBackgroundColor(LINE);
        var lp=size(-1,1);lp.leftMargin=dp(insetDp);l.addView(v,lp);return v;
    }
    final class Row extends LinearLayout {
        final TextView name,detail,value;
        final ImageView arrow;
        final View separator;
        Row(LinearLayout parent,int glyph,int color,String title,String sub,boolean link){
            super(a);setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);
            separator=parent.getChildCount()>0?divider(parent,62):null;
            pad(this,14,9);setMinimumHeight(dp(56));
            int iconColor=link?ACCENT:SOFT;
            ImageView badge=image(glyph,iconColor,20);
            int chipBg=link?Color.argb(dark()?34:20,Color.red(ACCENT),Color.green(ACCENT),Color.blue(ACCENT)):BG;
            badge.setBackground(round(chipBg,11));pad(badge,8,8);
            badge.setLayoutParams(size(dp(36),dp(36)));
            addView(badge);
            LinearLayout labels=stack(false);
            name=text(title,BODY,INK,true);labels.addView(name,full(0));
            detail=text(sub,SMALL,SOFT,false);detail.setLineSpacing(0,1.25f);
            detail.setVisibility(sub.isEmpty()?GONE:VISIBLE);labels.addView(detail,full(3));
            var lp=size(0,-2);lp.weight=1;lp.leftMargin=dp(12);lp.rightMargin=dp(8);addView(labels,lp);
            value=text("",14,color,true);
            value.setSingleLine(true);
            var config=getResources().getConfiguration();
            if(config.fontScale>1.25f||config.screenWidthDp<350){
                var vlp=size(-2,-2);vlp.topMargin=dp(6);
                labels.addView(value,vlp);
            }else{
                value.setGravity(Gravity.CENTER);value.setMaxWidth(dp(124));
                var vlp=size(-2,-2);vlp.rightMargin=link?dp(4):0;
                addView(value,vlp);
            }
            value.setVisibility(GONE);
            arrow=image(R.drawable.ic_chevron,SOFT,18);
            if(link){addView(arrow);ripple(this,Color.TRANSPARENT,8);asButton(this);}
            parent.addView(this,full(0));
        }
        void show(boolean on){setVisibility(on?VISIBLE:GONE);if(separator!=null)separator.setVisibility(on?VISIBLE:GONE);}
        void subtitle(String v){set(detail,v);detail.setVisibility(v.isEmpty()?GONE:VISIBLE);}
        void state(String label,int color){styleBadge(value,label,color);}
        void lock(boolean on){setEnabled(!on);setAlpha(on?.75f:1f);}
    }
    Row row(LinearLayout l,int id,int color,String title,String sub,View.OnClickListener click){
        Row r=new Row(l,id,color,title,sub,click!=null);
        if(click!=null)r.setOnClickListener(click);return r;
    }
    void choose(String title,String[] choices,String[] hints,int selected,IntConsumer accept,String... explanation){
        Dialog d=new Dialog(a);d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView sc=new ScrollView(a);LinearLayout content=stack(false);pad(content,20,14);sc.addView(content);
        View handle=new View(a);handle.setBackground(round(EDGE,4));
        var hlp=size(dp(38),dp(4));hlp.gravity=Gravity.CENTER_HORIZONTAL;hlp.bottomMargin=dp(14);
        content.addView(handle,hlp);
        content.addView(text(title,22,INK,true),full(0));
        if(explanation.length>0)note(content,explanation[0],8);
        for(int i=0;i<choices.length;i++){
            int j=i;LinearLayout item=stack(true);pad(item,14,14);
            boolean on=i==selected;
            rippleCard(item,on?TINT:CARD,16,on?ACCENT:LINE,on?Math.max(2,dp(3)/2):Math.max(1,dp(1)),ACCENT);
            var words=stack(false);words.addView(text(choices[i],BODY,INK,true),full(0));
            if(hints!=null&&i<hints.length&&hints[i]!=null&&!hints[i].isEmpty())words.addView(text(hints[i],SMALL,SOFT,false),full(4));
            item.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            if(on)item.addView(image(R.drawable.ic_checked,ACCENT,22));
            item.setSelected(on);asButton(item);
            item.setOnClickListener(v->{d.dismiss();accept.accept(j);});content.addView(item,full(10));
        }
        TextView cancel=button("Cancel",false);cancel.setOnClickListener(v->d.dismiss());
        var clp=full(14);clp.bottomMargin=dp(8);content.addView(cancel,clp);
        d.setContentView(sc);Window w=d.getWindow();
        if((a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0)
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        w.setBackgroundDrawable(round(BG,26,LINE,Math.max(1,dp(1))));w.setDimAmount(.65f);
        w.setGravity(Gravity.BOTTOM);d.show();w.setLayout(-1,-2);
    }
}
