package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.graphics.*;
import android.text.format.DateUtils;
import android.view.*;
import java.util.function.IntConsumer;

/** One day as a line. Where the watch sent nothing, there is no line. Drag to read a minute. */
final class DayPulseChart extends View {
    // A batch can skip a few minutes. Anything longer is a real gap and stays blank.
    private static final int JOIN=5;
    private final NightUi u;
    private final DayPulse day;
    private final IntConsumer pick;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line=new Path();
    private final int low,high,step;
    private int chosen=-1;
    private float left,right,downX,downY;

    DayPulseChart(NightUi u,DayPulse day,IntConsumer pick){
        super(u.a);this.u=u;this.day=day;this.pick=pick;
        // At least 40 bpm tall, so a calm day does not look dramatic.
        int pad=Math.max(5,(40-(day.high-day.low)+1)/2);
        low=Math.max(0,(day.low-pad)/10*10);high=(day.high+pad+9)/10*10;
        step=high-low>120?40:20;
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setContentDescription("Heart rate over the last 24 hours, "+day.low+" to "+day.high+" beats per minute. "
            +day.covered/60+" of 24 hours have readings.");
    }
    private float x(float minute){return left+(right-left)*minute/DayPulse.MINUTES;}
    private float y(float bpm){
        float top=u.dp(8),bottom=getHeight()-u.dp(28);
        return bottom-(bottom-top)*(bpm-low)/(high-low);
    }
    private Paint words(Paint.Align align){
        paint.setStyle(Paint.Style.FILL);paint.setColor(SOFT);paint.setTypeface(u.face(false));paint.setTextAlign(align);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,14,getResources().getDisplayMetrics()));
        return paint;
    }
    @Override protected void onDraw(Canvas c){
        left=words(Paint.Align.LEFT).measureText("000")+u.dp(8);
        right=getWidth()-u.dp(6);
        for(int v=(low+step-1)/step*step;v<=high;v+=step){
            paint.setColor(LINE);paint.setStrokeWidth(Math.max(1,u.dp(1)));
            c.drawLine(left,y(v),right,y(v),paint);
            var p=words(Paint.Align.RIGHT);
            c.drawText(Integer.toString(v),left-u.dp(8),y(v)-(p.ascent()+p.descent())/2,p);
        }
        float base=getHeight()-u.dp(6);
        c.drawText(hour(0),left,base,words(Paint.Align.LEFT));
        c.drawText(hour(DayPulse.MINUTES/2),x(DayPulse.MINUTES/2f),base,words(Paint.Align.CENTER));
        c.drawText("Now",right,base,words(Paint.Align.RIGHT));

        line.reset();
        int last=-1,run=0;
        float px=0,py=0;
        for(int i=0;i<=DayPulse.MINUTES;i++){
            int bpm=i<DayPulse.MINUTES?day.bpm(i):0;
            if(i<DayPulse.MINUTES&&bpm==0)continue;
            if(last<0||i==DayPulse.MINUTES||i-last>JOIN){
                // A lone minute has no line of its own, so mark it with a dot.
                if(run==1){paint.setStyle(Paint.Style.FILL);paint.setColor(INK);c.drawCircle(px,py,u.dp(2),paint);}
                if(i==DayPulse.MINUTES)break;
                px=x(i+.5f);py=y(bpm);line.moveTo(px,py);run=1;
            }else{px=x(i+.5f);py=y(bpm);line.lineTo(px,py);run++;}
            last=i;
        }
        paint.setStyle(Paint.Style.STROKE);paint.setColor(INK);paint.setStrokeWidth(u.dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(line,paint);
        if(chosen>=0){
            float cx=x(chosen+.5f),cy=y(day.bpm(chosen));
            paint.setStrokeWidth(Math.max(1,u.dp(1)));paint.setColor(EDGE);
            c.drawLine(cx,u.dp(8),cx,getHeight()-u.dp(28),paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(CARD);c.drawCircle(cx,cy,u.dp(7),paint);
            paint.setColor(ACCENT);c.drawCircle(cx,cy,u.dp(5),paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }
    private String hour(int minute){
        return DateUtils.formatDateTime(getContext(),day.start+minute*DayPulse.MINUTE,DateUtils.FORMAT_SHOW_TIME);
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE -> {
                if(right<=left)return true;
                int at=Math.round((e.getX()-left)/(right-left)*DayPulse.MINUTES);
                int found=-1;
                for(int d=0;d<=20&&found<0;d++){
                    if(day.bpm(at-d)>0)found=at-d;else if(day.bpm(at+d)>0)found=at+d;
                }
                // Sideways reads the chart. Up and down still scrolls the page.
                if(e.getActionMasked()==MotionEvent.ACTION_DOWN){downX=e.getX();downY=e.getY();}
                else if(Math.abs(e.getX()-downX)>Math.max(u.dp(6),Math.abs(e.getY()-downY)))
                    getParent().requestDisallowInterceptTouchEvent(true);
                if(found!=chosen){chosen=found;pick.accept(found);invalidate();}
                return true;
            }
            default -> {return true;}
        }
    }
}
