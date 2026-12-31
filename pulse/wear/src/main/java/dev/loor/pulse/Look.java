package dev.loor.pulse;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import dev.loor.brand.Digits;
import java.util.function.IntConsumer;

/** Shared watch typography, surfaces and controls. */
final class Look {
    static final int INK=0xffe8eff1,SOFT=0xffafbfc6,ACCENT=0xff9cc4f7,ON_ACCENT=0xff10202c,TINT=0xff263946,EDGE=0xff7a919d,
        GLASS=0xffa5d0d5,TRACK=0xff1d2b33,WARN=0xfff2c078,STOP=0xffffb4a8;
    static final int CARD=0xff16232b,CARD_EDGE=0xff698391,CHIP=0xff223440,RIPPLE=0x18ffffff;

    static boolean toPhone(Context context){
        return context.getSharedPreferences("mac",0).getBoolean("phone",false);
    }
    static String target(Context context){return toPhone(context)?"phone":"Mac";}
    static String saved(Context context){return "Saved on "+target(context);}

    static int dp(Context context,float value){
        return Math.round(value*context.getResources().getDisplayMetrics().density);
    }
    static Typeface face(Activity a,boolean strong){
        return a.getResources().getFont(strong?R.font.atkinson_semibold:R.font.atkinson_regular);
    }
    private static GradientDrawable surface(int fill,int radius,int edge,int stroke){
        var shape=new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(radius);
        if(stroke>0)shape.setStroke(stroke,edge);
        return shape;
    }
    static void pill(View view,int fill,int ink,int radius){
        Context context=view.getContext();
        int edge=fill==TINT?EDGE:CARD_EDGE;
        int stroke=fill==TINT||fill==CARD?dp(context,1):0;
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),surface(fill,radius,edge,stroke),null));
        if(view instanceof Button button)button.setTextColor(ink);
        view.setStateListAnimator(null);
    }
    private static void feedback(View view,int effect){
        var session=PulseService.active;
        if(view.hasWindowFocus()&&!DirectActivity.busy&&(session==null||!session.night))
            view.performHapticFeedback(effect);
    }
    static void complete(View view){feedback(view,HapticFeedbackConstants.CONFIRM);}
    static void error(View view){feedback(view,HapticFeedbackConstants.REJECT);}
    static void click(View view,Runnable action){
        view.setOnClickListener(v->{
            feedback(v,HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
    }
    static Digits digits(Context context,int height){
        var digits=new Digits(context,GLASS,height);
        digits.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return digits;
    }

    /** A scrolling list with space for the first and last rows to clear the bezel. */
    static final class Menu {
        final ScrollView scroll;
        final LinearLayout list;
        private final Activity a;
        private final float widthDp,rotaryFactor;
        private ObjectAnimator rotaryAnimation;
        private float rotaryTarget;
        private IntConsumer step;
        private View stepRow;
        private boolean compact,fixed;
        private float fraction=-1;
        private final Paint ring=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds=new RectF();
        void progress(float value){
            fraction=Math.max(0,Math.min(1,value));
            scroll.invalidate();
        }
        // Measure real labels and targets before centering. Overflow retains the
        // menu's end clearances, touch scrolling and rotary handling.
        void fixed(){
            fixed=true;
            list.setGravity(Gravity.CENTER_HORIZONTAL);
            scroll.requestLayout();
        }
        private boolean large(){
            return a.getResources().getConfiguration().fontScale>1.05f||widthDp<190;
        }
        TextView line(String words,int tone,float sp){
            var view=label(words,tone,sp,true,Gravity.CENTER);
            view.setLineSpacing(0,1);
            list.addView(view,-2,-2);
            return view;
        }
        TextView cap(String words,int tone){return line(words,tone,13);}
        Button key(String words,boolean primary,Runnable action){
            var b=control(words,primary);
            b.setPadding(0,0,0,0);
            b.setIncludeFontPadding(false);
            b.setMinHeight(dp(a,48));
            b.setLetterSpacing(0);
            b.setTextSize(13);
            b.setGravity(Gravity.CENTER);
            click(b,action);
            return b;
        }
        void row(int width,Button... buttons){
            var row=new LinearLayout(a);
            row.setGravity(Gravity.CENTER);
            row.setBaselineAligned(false);
            boolean stack=large();
            if(stack)row.setOrientation(LinearLayout.VERTICAL);
            for(var b:buttons){
                var lp=new LinearLayout.LayoutParams(stack?-1:dp(a,width),-2);
                if(row.getChildCount()>0){
                    if(stack)lp.topMargin=dp(a,4);else lp.setMarginStart(dp(a,4));
                }
                row.addView(b,lp);
            }
            var frame=new LinearLayout.LayoutParams(stack?-1:-2,-2);
            frame.topMargin=dp(a,4);
            list.addView(row,frame);
        }
        Button single(String words,boolean primary,Runnable action){
            var b=key(words,primary,action);
            row(92,b);
            return b;
        }
        Button pair(String first,Runnable action,String second,Runnable other){
            var b=key(first,true,action);
            row(56,b,key(second,false,other));
            return b;
        }
        void grid(Button... buttons){
            for(int i=0;i<buttons.length;i+=2){
                int width=buttons.length>4?48:66;
                if(i+1<buttons.length)row(width,buttons[i],buttons[i+1]);
                else row(width,buttons[i]);
            }
        }
        /** Compact launcher tile with a colored vector icon over a crisp one-word label. */
        View iconKey(int icon,int tone,String words,boolean primary,Runnable action){
            boolean stack=large();
            var cell=new LinearLayout(a){
                @Override public CharSequence getAccessibilityClassName(){return Button.class.getName();}
            };
            cell.setOrientation(stack?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPaddingRelative(dp(a,stack?10:4),dp(a,stack?6:4),dp(a,stack?10:4),dp(a,stack?6:4));
            cell.setMinimumHeight(dp(a,48));
            pill(cell,primary?GLASS:CARD,primary?ON_ACCENT:INK,dp(a,stack?24:18));
            var image=glyph(icon,primary?ON_ACCENT:tone);
            int iconDp=stack?20:19;
            cell.addView(image,dp(a,iconDp),dp(a,iconDp));
            var text=label(words,primary?ON_ACCENT:INK,stack?14:11,true,Gravity.CENTER);
            text.setSingleLine(!words.contains("\n"));
            text.setLineSpacing(0,0.95f);
            var tlp=new LinearLayout.LayoutParams(-2,-2);
            if(stack)tlp.setMarginStart(dp(a,8));else tlp.topMargin=dp(a,2);
            cell.addView(text,tlp);
            cell.setFocusable(true);
            click(cell,action);
            return cell;
        }
        void iconGrid(View... tiles){
            boolean stack=large();
            int width=widthDp>=215?68:58;
            for(int i=0;i<tiles.length;i+=2){
                var row=new LinearLayout(a);
                row.setGravity(Gravity.CENTER);
                row.setBaselineAligned(false);
                if(stack)row.setOrientation(LinearLayout.VERTICAL);
                for(int j=0;j<2&&i+j<tiles.length;j++){
                    var lp=new LinearLayout.LayoutParams(stack?-1:dp(a,width),-2);
                    if(row.getChildCount()>0){
                        if(stack)lp.topMargin=dp(a,5);else lp.setMarginStart(dp(a,5));
                    }
                    row.addView(tiles[i+j],lp);
                }
                var frame=new LinearLayout.LayoutParams(stack?-1:-2,-2);
                frame.topMargin=dp(a,5);
                list.addView(row,frame);
            }
        }

        // A stack can fit vertically but still lose a long heading or a
        // bottom action at the round bezel. Check the furthest corners of
        // centered labels and the rounded ends of horizontal control rows.
        private int faceTop(int diameter,int space){
            int top=space/2;
            if(!a.getResources().getConfiguration().isScreenRound())return top;
            // Permit a small shift toward the equator for a wider cap.
            int low=dp(a,4),high=space-low;
            float radius=diameter/2f-dp(a,fraction>=0?4:1);
            float y=-(list.getMeasuredHeight()+space)/2f;
            for(int i=0;i<list.getChildCount();i++){
                View child=list.getChildAt(i);
                if(child.getVisibility()==View.GONE)continue;
                var lp=(LinearLayout.LayoutParams)child.getLayoutParams();
                y+=lp.topMargin;
                float h=child.getMeasuredHeight();
                if(child instanceof TextView||child instanceof LinearLayout){
                    float corner=child instanceof TextView?0:dp(a,22);
                    float x=child.getMeasuredWidth()/2f-corner;
                    float r=radius-corner;
                    if(x>r)return -1;
                    float limit=corner+(float)Math.sqrt(r*r-x*x);
                    low=Math.max(low,(int)Math.ceil(-limit-y));
                    high=Math.min(high,(int)Math.floor(limit-y-h));
                    if(low>high)return -1;
                }
                y+=h+lp.bottomMargin;
            }
            return Math.max(low,Math.min(top,high));
        }
        void compact(){compact=true;scroll.requestLayout();}
        private View.OnLayoutChangeListener restoreScroll;

        Menu(Activity activity){
            a=activity;
            var metrics=a.getResources().getDisplayMetrics();
            widthDp=metrics.widthPixels/metrics.density;
            rotaryFactor=ViewConfiguration.get(a).getScaledVerticalScrollFactor();
            scroll=new ScrollView(a){
                @Override protected void onMeasure(int widthSpec,int heightSpec){
                    int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
                    if(fixed&&!large()){
                        int side=Math.max(0,(w-dp(a,154))/2);
                        list.setPadding(side,0,side,0);
                        super.onMeasure(widthSpec,heightSpec);
                        int space=h-list.getMeasuredHeight();
                        int top=space<dp(a,8)?-1:faceTop(Math.min(w,h),space);
                        if(top>=0){
                            list.setPadding(side,top,side,space-top);
                            super.onMeasure(widthSpec,heightSpec);
                            return;
                        }
                    }
                    padList(w,h);
                    super.onMeasure(widthSpec,heightSpec);
                }
                @Override protected void dispatchDraw(Canvas canvas){
                    super.dispatchDraw(canvas);
                    if(fraction<0)return;
                    int r=Math.min(getWidth(),getHeight())/2-dp(a,2);
                    int x=getWidth()/2,y=getHeight()/2+getScrollY();
                    bounds.set(x-r,y-r,x+r,y+r);
                    ring.setStyle(Paint.Style.STROKE);
                    ring.setStrokeWidth(dp(a,3));
                    ring.setColor(TRACK);
                    canvas.drawOval(bounds,ring);
                    ring.setColor(GLASS);
                    canvas.drawArc(bounds,-90,360*fraction,false,ring);
                }
                @Override public boolean dispatchTouchEvent(MotionEvent event){
                    if(event.getActionMasked()==MotionEvent.ACTION_DOWN)stopRotary();
                    return super.dispatchTouchEvent(event);
                }
            };
            scroll.setBackgroundColor(0xff000000);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            scroll.setFocusable(true);
            scroll.setFocusableInTouchMode(true);
            scroll.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            list=new LinearLayout(a);
            list.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(list);
            scroll.setOnGenericMotionListener((v,event)->{
                if(event.getAction()!=MotionEvent.ACTION_SCROLL||!event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER))return false;
                if(step!=null&&stepRow.isShown()&&stepRow.getTop()>=scroll.getScrollY()&&stepRow.getBottom()<=scroll.getScrollY()+scroll.getHeight()){
                    float axis=event.getAxisValue(MotionEvent.AXIS_SCROLL);
                    if(axis!=0)step.accept(axis<0?1:-1);
                    return true;
                }
                rotary(-event.getAxisValue(MotionEvent.AXIS_SCROLL)*rotaryFactor);
                return true;
            });
        }
        private void padList(int width,int height){
            boolean round=a.getResources().getConfiguration().isScreenRound();
            int diameter=Math.min(width,height);
            int side=round?Math.round(width*.12f):dp(a,16);
            if(fixed&&!large())side=Math.max(0,(width-dp(a,154))/2);
            int top=round?Math.round(diameter*(compact?.105f:.19f)):dp(a,12);
            int bottom=round?Math.round(diameter*.20f):dp(a,16);
            if(fixed&&round)top=bottom=Math.round(diameter*.23f);
            if(list.getPaddingLeft()!=side||list.getPaddingTop()!=top||list.getPaddingBottom()!=bottom)
                list.setPadding(side,top,side,bottom);
        }
        private void rotary(float delta){
            if(rotaryAnimation!=null&&rotaryAnimation.isRunning())rotaryAnimation.cancel();
            else if(Math.abs(rotaryTarget-scroll.getScrollY())>=1)rotaryTarget=scroll.getScrollY();
            int range=Math.max(0,list.getHeight()-scroll.getHeight());
            rotaryTarget=Math.max(0,Math.min(range,rotaryTarget+delta));
            int target=Math.round(rotaryTarget);
            if(target==scroll.getScrollY())return;
            rotaryAnimation=ObjectAnimator.ofInt(scroll,"scrollY",target);
            rotaryAnimation.setInterpolator(new DecelerateInterpolator());
            rotaryAnimation.setDuration(140);
            rotaryAnimation.start();
        }
        private void stopRotary(){
            if(rotaryAnimation!=null)rotaryAnimation.cancel();
            rotaryTarget=scroll.getScrollY();
        }
        void clear(){clear(false);}
        void clear(boolean preserveScroll){
            stopRotary();
            compact=fixed=false;
            fraction=-1;
            list.setGravity(Gravity.START);
            scroll.invalidate();
            step=null;
            stepRow=null;
            if(restoreScroll!=null)list.removeOnLayoutChangeListener(restoreScroll);
            int y=preserveScroll?scroll.getScrollY():0;
            list.removeAllViews();
            if(y==0){
                scroll.scrollTo(0,0);
                if(!preserveScroll)scroll.requestFocus();
                restoreScroll=null;
                return;
            }
            restoreScroll=(v,l,t,r,b,oldL,oldT,oldR,oldB)->{
                list.removeOnLayoutChangeListener(restoreScroll);
                restoreScroll=null;
                scroll.scrollTo(0,y);
            };
            list.addOnLayoutChangeListener(restoreScroll);
        }

        private TextView label(String words,int color,float size,boolean strong,int gravity){
            var label=new TextView(a);
            label.setText(words);
            label.setTextColor(color);
            label.setTypeface(face(a,strong));
            label.setGravity(gravity);
            label.setTextSize(size);
            label.setLineSpacing(0,1.1f);
            label.setIncludeFontPadding(false);
            return label;
        }
        TextView text(String words,int color,float size,boolean strong){
            if(fixed)return line(words,color,strong?15:13);
            var label=label(words,color,widthDp*size,strong,Gravity.CENTER);
            var lp=new LinearLayout.LayoutParams(-1,-2);
            lp.topMargin=lp.bottomMargin=dp(a,compact?1:4);
            list.addView(label,lp);
            return label;
        }
        void brand(){
            var row=new LinearLayout(a);
            row.setGravity(Gravity.CENTER);
            row.addView(glyph(R.drawable.status_mark,GLASS),dp(a,21),dp(a,21));
            var lp=new LinearLayout.LayoutParams(-2,-2);
            lp.setMarginStart(dp(a,4));
            row.addView(label("BodyReadout",GLASS,15,true,Gravity.CENTER),lp);
            var frame=new LinearLayout.LayoutParams(-1,-2);
            frame.bottomMargin=dp(a,8);
            list.addView(row,frame);
        }
        TextView title(String words){return text(words,INK,.093f,true);}
        TextView body(String words){return text(words,SOFT,.072f,false);}
        TextView alert(String words){return text(words,WARN,.072f,true);}
        void section(String words){
            var caption=label(words,SOFT,12,true,Gravity.START);
            caption.setAccessibilityHeading(true);
            caption.setPaddingRelative(dp(a,10),0,0,0);
            var lp=new LinearLayout.LayoutParams(-1,-2);
            lp.topMargin=dp(a,12);
            lp.bottomMargin=dp(a,3);
            list.addView(caption,lp);
        }
        private ImageView glyph(int icon,int tint){
            var image=new ImageView(a);
            image.setImageResource(icon);
            image.setColorFilter(tint);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            return image;
        }
        void addRow(View row,int margin){
            var lp=new LinearLayout.LayoutParams(-1,-2);
            lp.topMargin=dp(a,margin);
            list.addView(row,lp);
        }
        // One accessible tap target, including the destination and its delivery state.
        void tile(int icon,int tone,String words,String note,boolean primary,Runnable action){
            tile(icon,tone,words,note,primary,note!=null,action);
        }
        View tile(int icon,int tone,String words,String note,boolean primary,boolean chevron,Runnable action){
            var row=new LinearLayout(a){
                @Override public CharSequence getAccessibilityClassName(){return Button.class.getName();}
            };
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(dp(a,9),dp(a,6),dp(a,10),dp(a,6));
            row.setMinimumHeight(dp(a,primary?54:48));
            pill(row,primary?GLASS:CARD,primary?ON_ACCENT:INK,dp(a,primary?100:22));
            var image=glyph(icon,primary?ON_ACCENT:tone);
            int iconSize=dp(a,primary?24:20);
            int slot=dp(a,30);
            var chip=new FrameLayout(a);
            if(!primary)chip.setBackground(surface(CHIP,dp(a,11),0,0));
            chip.addView(image,new FrameLayout.LayoutParams(iconSize,iconSize,Gravity.CENTER));
            row.addView(chip,slot,slot);

            var labels=new LinearLayout(a);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPaddingRelative(dp(a,8),0,0,0);
            row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            labels.addView(label(words,primary?ON_ACCENT:INK,primary?16:14,true,Gravity.START));
            if(note!=null)labels.addView(label(note,primary?ON_ACCENT:tone,12,false,Gravity.START));
            if(chevron)row.addView(glyph(R.drawable.menu_next,primary?ON_ACCENT:SOFT),dp(a,15),dp(a,15));
            labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            row.setContentDescription(note==null?words:words+", "+note);
            row.setFocusable(true);
            click(row,action);
            addRow(row,5);
            return row;
        }

        private LinearLayout statusCard(String words,int tone){
            var row=new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(dp(a,11),dp(a,8),dp(a,11),dp(a,8));
            row.setBackground(surface(CARD,dp(a,22),CARD_EDGE,dp(a,1)));
            var marker=new View(a);
            marker.setBackground(surface(tone,dp(a,2),0,0));
            row.addView(marker,dp(a,3),dp(a,22));
            var content=new LinearLayout(a);
            content.setOrientation(LinearLayout.VERTICAL);
            var lp=new LinearLayout.LayoutParams(0,-2,1);
            lp.setMarginStart(dp(a,8));
            row.addView(content,lp);
            content.addView(label(words,tone,15,true,Gravity.START));
            addRow(row,5);
            return content;
        }
        TextView card(String title,String detail,int tone){
            return cardDetail(statusCard(title,tone),detail);
        }
        private TextView cardDetail(LinearLayout content,String detail){
            var label=label(detail,SOFT,13,false,Gravity.START);
            content.addView(label);
            return label;
        }
        record ProgressCard(View card,TextView detail,ProgressBar bar){
            void update(String words,float fraction){
                if(!words.contentEquals(detail.getText()))detail.setText(words);
                bar.setProgress(Math.round(fraction*bar.getMax()));
            }
        }
        ProgressCard progressCard(String title,String detail,int tone){
            var content=statusCard(title,tone);
            var label=cardDetail(content,detail);
            var bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            int radius=dp(a,3);
            var layers=new LayerDrawable(new Drawable[]{
                surface(TRACK,radius,0,0),
                new ClipDrawable(surface(tone,radius,0,0),Gravity.START,ClipDrawable.HORIZONTAL)
            });
            layers.setId(0,android.R.id.background);
            layers.setId(1,android.R.id.progress);
            bar.setProgressDrawable(layers);
            bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var lp=new LinearLayout.LayoutParams(-1,dp(a,5));
            lp.topMargin=dp(a,6);
            content.addView(bar,lp);
            return new ProgressCard((View)content.getParent(),label,bar);
        }
        Digits lineTimer(){
            var timer=digits(a,dp(a,28));
            list.addView(timer,-1,-2);
            return timer;
        }
        Digits readout(String value,String description){
            var digits=digits(a,dp(a,40));
            digits.set(value);
            digits.setContentDescription(description);
            addRow(digits,4);
            return digits;
        }
        void stepper(int initial,int limit,String suffix,IntConsumer onChange){
            var row=new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            var count=label("",GLASS,20,true,Gravity.CENTER);
            count.setSingleLine();
            count.setAutoSizeTextTypeUniformWithConfiguration(12,20,1,TypedValue.COMPLEX_UNIT_SP);
            count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            var labels=new LinearLayout(a);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setGravity(Gravity.CENTER);
            labels.addView(count,new LinearLayout.LayoutParams(-1,dp(a,24)));
            var unit=label(suffix,SOFT,12,false,Gravity.CENTER);
            unit.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            labels.addView(unit);

            var minus=control("−",false);
            var plus=control("+",false);
            minus.setContentDescription("Remove one rep");
            plus.setContentDescription("Add one rep");
            int target=dp(a,48);
            row.addView(minus,target,target);
            row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            row.addView(plus,target,target);

            class Reps {
                int value=initial;
                void display(){
                    count.setText(Integer.toString(value));
                    count.setContentDescription(value+" "+suffix);
                }
                void adjust(int delta){
                    value=Math.max(0,Math.min(limit,value+delta));
                    display();
                    onChange.accept(value);
                }
            }
            var reps=new Reps();
            click(minus,()->reps.adjust(-1));
            click(plus,()->reps.adjust(1));
            stepRow=row;
            step=reps::adjust;
            reps.display();
            addRow(row,5);
        }
        Button control(String words,boolean primary){
            var button=new Button(a);
            button.setAllCaps(false);
            button.setText(words);
            button.setTypeface(face(a,true));
            button.setTextSize(15);
            button.setPadding(dp(a,7),dp(a,6),dp(a,7),dp(a,6));
            button.setMinWidth(0);
            button.setMinimumWidth(dp(a,48));
            button.setMinimumHeight(dp(a,48));
            pill(button,primary?GLASS:CARD,primary?ON_ACCENT:INK,dp(a,primary?100:22));
            return button;
        }
        Button button(String words,boolean primary,Runnable action){
            if(fixed)return single(words,primary,action);
            var button=control(words,primary);
            addRow(button,5);
            click(button,action);
            return button;
        }
    }
}
