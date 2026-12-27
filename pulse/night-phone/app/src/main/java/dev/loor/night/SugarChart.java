package dev.loor.night;

import static dev.loor.night.NightUi.*;
import android.graphics.*;
import android.text.format.DateUtils;
import android.view.*;
import java.util.*;
import java.util.function.Consumer;

/** Every reading as a dot. Those of the chosen kind are filled and joined, the rest are outlines. */
final class SugarChart extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final NightUi u;
    private final Consumer<SugarHistory.Reading> pick;
    private List<SugarHistory.Reading> all=List.of();
    private SugarHistory.Reading chosen;
    private int[] usual;
    private long from,to;
    private int low,high;
    private float left;
    SugarChart(NightUi u,Consumer<SugarHistory.Reading> pick){
        super(u.a);this.u=u;this.pick=pick;setClickable(true);
        // The list below says the same, one reading at a time.
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    void show(List<SugarHistory.Reading> all,SugarHistory.Reading chosen,int[] usual){
        this.all=all;this.chosen=chosen;this.usual=usual;
        to=Math.max(System.currentTimeMillis(),all.get(all.size()-1).at());
        from=Math.min(all.get(0).at(),to-6*DateUtils.DAY_IN_MILLIS);
        low=Integer.MAX_VALUE;high=0;
        for(var r:all){low=Math.min(low,r.value());high=Math.max(high,r.value());}
        // At least 60 apart, so a small change does not look like a big one.
        int pad=Math.max(10,(60-(high-low)+1)/2);
        low=Math.max(0,(low-pad)/10*10);high=(high+pad+9)/10*10;
        invalidate();
    }
    private float x(long at){return left+u.dp(8)+(getWidth()-left-u.dp(18))*(at-from)/(float)Math.max(1,to-from);}
    private float y(int v){float top=u.dp(12),bottom=getHeight()-u.dp(34);return bottom-(bottom-top)*(v-low)/(float)(high-low);}
    private Paint paint(int sp,int color){
        paint.setStyle(Paint.Style.FILL);paint.setColor(color);paint.setTypeface(u.face(false));paint.setTextAlign(Paint.Align.LEFT);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,sp,getResources().getDisplayMetrics()));
        return paint;
    }
    @Override protected void onDraw(Canvas c){
        if(chosen==null)return;
        left=paint(SMALL,SOFT).measureText("000")+u.dp(8);
        if(usual!=null)c.drawRect(left,y(Math.min(high,usual[1])),getWidth(),y(Math.max(low,usual[0])),paint(SMALL,TINT));
        int step=high-low>240?100:high-low>90?50:20;
        for(int v=(low+step-1)/step*step;v<=high;v+=step){
            c.drawRect(left,y(v),getWidth(),y(v)+Math.max(1,u.dp(1)),paint(SMALL,LINE));
            var p=paint(SMALL,SOFT);p.setTextAlign(Paint.Align.RIGHT);c.drawText(Integer.toString(v),left-u.dp(8),y(v)+u.dp(5),p);
        }
        float base=getHeight()-u.dp(8);
        c.drawText(DateUtils.formatDateTime(getContext(),from,DateUtils.FORMAT_SHOW_DATE|DateUtils.FORMAT_ABBREV_MONTH|DateUtils.FORMAT_NO_YEAR),left,base,paint(SMALL,SOFT));
        var p=paint(SMALL,SOFT);p.setTextAlign(Paint.Align.RIGHT);c.drawText("Today",getWidth(),base,p);

        SugarHistory.Reading last=null;
        for(var r:all)if(same(r)){
            if(last!=null){paint(SMALL,SOFT).setStrokeWidth(u.dp(2));c.drawLine(x(last.at()),y(last.value()),x(r.at()),y(r.value()),paint);}
            last=r;
        }
        for(var r:all)if(!same(r)){
            c.drawCircle(x(r.at()),y(r.value()),u.dp(5),paint(SMALL,CARD));
            paint(SMALL,EDGE).setStyle(Paint.Style.STROKE);paint.setStrokeWidth(u.dp(2));c.drawCircle(x(r.at()),y(r.value()),u.dp(5),paint);
        }
        for(var r:all)if(same(r)&&r!=chosen)c.drawCircle(x(r.at()),y(r.value()),u.dp(6),paint(SMALL,INK));
        c.drawCircle(x(chosen.at()),y(chosen.value()),u.dp(12),paint(SMALL,CARD));
        c.drawCircle(x(chosen.at()),y(chosen.value()),u.dp(9),paint(SMALL,ACCENT));
    }
    private boolean same(SugarHistory.Reading r){return Objects.equals(r.when(),chosen.when());}
    @Override public boolean onTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_UP&&chosen!=null){
            SugarHistory.Reading near=null;double best=u.dp(44);
            for(var r:all){double d=Math.hypot(x(r.at())-e.getX(),y(r.value())-e.getY());if(d<best){best=d;near=r;}}
            if(near!=null&&near!=chosen){playSoundEffect(SoundEffectConstants.CLICK);pick.accept(near);}
        }
        return super.onTouchEvent(e);
    }
}
