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
    private final Paint dash=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint series=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath=new Path();
    private final Path seriesPath=new Path();
    private final RectF bandRect=new RectF();
    private final RectF pillRect=new RectF();
    private final NightUi u;
    private final Consumer<SugarHistory.Reading> pick;
    private List<SugarHistory.Reading> all=List.of();
    private SugarHistory.Reading chosen;
    private int[] usual;
    private long from,to;
    private int low,high;
    private float left,right;
    SugarChart(NightUi u,Consumer<SugarHistory.Reading> pick){
        super(u.a);this.u=u;this.pick=pick;setClickable(true);
        // The list below says the same, one reading at a time.
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        dash.setStyle(Paint.Style.STROKE);
        dash.setPathEffect(new DashPathEffect(new float[]{u.dp(4),u.dp(4)},0));
        series.setStyle(Paint.Style.STROKE);
        series.setStrokeCap(Paint.Cap.ROUND);
        series.setStrokeJoin(Paint.Join.ROUND);
        series.setStrokeWidth(2.5f*getResources().getDisplayMetrics().density);
    }
    void show(List<SugarHistory.Reading> all,SugarHistory.Reading chosen,int[] usual,int days){
        this.all=all;this.chosen=chosen;this.usual=usual;
        to=Math.max(System.currentTimeMillis(),all.get(all.size()-1).at());
        from=to-days*DateUtils.DAY_IN_MILLIS;
        low=Integer.MAX_VALUE;high=0;
        for(var r:all){low=Math.min(low,r.value());high=Math.max(high,r.value());}
        // At least 60 apart, so a small change does not look like a big one.
        int pad=Math.max(10,(60-(high-low)+1)/2);
        low=Math.max(0,(low-pad)/10*10);high=(high+pad+9)/10*10;
        invalidate();
    }
    private float x(long at){
        float start=left+u.dp(8);
        float span=Math.max(1f,right-start);
        return start+span*(at-from)/(float)Math.max(1,to-from);
    }
    private float y(int v){
        float top=u.dp(16),bottom=getHeight()-u.dp(34);
        return bottom-(bottom-top)*(v-low)/(float)(high-low);
    }
    private Paint paint(int sp,int color){return paint(sp,color,false);}
    private Paint paint(int sp,int color,boolean strong){
        paint.setStyle(Paint.Style.FILL);paint.setColor(color);paint.setTypeface(u.face(strong));paint.setTextAlign(Paint.Align.LEFT);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,sp,getResources().getDisplayMetrics()));
        return paint;
    }
    @Override protected void onDraw(Canvas c){
        if(chosen==null||getWidth()<=0||getHeight()<=0)return;
        left=paint(SMALL,SOFT).measureText("000")+u.dp(8);
        right=getWidth()-u.dp(14);
        float xAxisY=getHeight()-u.dp(34);

        if(usual!=null){
            float topBand=y(Math.min(high,usual[1])),botBand=y(Math.max(low,usual[0]));
            if(botBand>topBand){
                bandRect.set(left,topBand,right,botBand);
                c.drawRoundRect(bandRect,u.dp(6),u.dp(6),paint(SMALL,TINT));
                dash.setColor((ACCENT&0xffffff)|0x44000000);
                dash.setStrokeWidth(Math.max(1,u.dp(1)));
                linePath.reset();linePath.moveTo(left+u.dp(4),topBand);linePath.lineTo(right-u.dp(4),topBand);c.drawPath(linePath,dash);
                linePath.reset();linePath.moveTo(left+u.dp(4),botBand);linePath.lineTo(right-u.dp(4),botBand);c.drawPath(linePath,dash);
                if(botBand-topBand>=u.dp(18)){
                    var up=paint(12,SOFT,true);up.setTextAlign(Paint.Align.RIGHT);
                    var ufm=up.getFontMetrics();
                    float uy=Math.min(topBand+u.dp(4)-ufm.ascent,(topBand+botBand)/2f-(ufm.ascent+ufm.descent)/2f);
                    c.drawText("Usual",right-u.dp(8),uy,up);
                }
            }
        }

        int step=high-low>240?100:high-low>90?50:20;
        dash.setColor(LINE);dash.setStrokeWidth(Math.max(1,u.dp(1)));
        for(int v=(low+step-1)/step*step;v<=high;v+=step){
            float yv=y(v);
            linePath.reset();linePath.moveTo(left,yv);linePath.lineTo(right,yv);
            c.drawPath(linePath,dash);
            var p=paint(SMALL,SOFT);p.setTextAlign(Paint.Align.RIGHT);
            var fm=p.getFontMetrics();
            c.drawText(Integer.toString(v),left-u.dp(8),yv-(fm.ascent+fm.descent)/2f,p);
        }

        float base=getHeight()-u.dp(8);
        c.drawText(DateUtils.formatDateTime(getContext(),from,DateUtils.FORMAT_SHOW_DATE|DateUtils.FORMAT_ABBREV_MONTH|DateUtils.FORMAT_NO_YEAR),left,base,paint(SMALL,SOFT));
        if(to-from>=3*DateUtils.DAY_IN_MILLIS){
            long mid=from+(to-from)/2;
            var mp=paint(SMALL,SOFT);mp.setTextAlign(Paint.Align.CENTER);
            c.drawText(DateUtils.formatDateTime(getContext(),mid,DateUtils.FORMAT_SHOW_DATE|DateUtils.FORMAT_ABBREV_MONTH|DateUtils.FORMAT_NO_YEAR),(left+right)/2f,base,mp);
        }
        var rp=paint(SMALL,SOFT);rp.setTextAlign(Paint.Align.RIGHT);c.drawText("Today",right,base,rp);

        seriesPath.reset();
        boolean started=false;
        for(var r:all)if(same(r)){
            float rx=x(r.at()),ry=y(r.value());
            if(!started){seriesPath.moveTo(rx,ry);started=true;}
            else seriesPath.lineTo(rx,ry);
        }
        if(started){series.setColor(SOFT);c.drawPath(seriesPath,series);}

        float cx=x(chosen.at()),cy=y(chosen.value());
        if(cy+u.dp(12)<xAxisY){
            dash.setColor((ACCENT&0xffffff)|0x66000000);
            dash.setStrokeWidth(Math.max(1,u.dp(1)));
            linePath.reset();linePath.moveTo(cx,cy+u.dp(12));linePath.lineTo(cx,xAxisY);
            c.drawPath(linePath,dash);
        }

        for(var r:all)if(!same(r)){
            c.drawCircle(x(r.at()),y(r.value()),u.dp(5),paint(SMALL,CARD));
            paint(SMALL,EDGE).setStyle(Paint.Style.STROKE);paint.setStrokeWidth(u.dp(2));c.drawCircle(x(r.at()),y(r.value()),u.dp(5),paint);
        }
        for(var r:all)if(same(r)&&r!=chosen)c.drawCircle(x(r.at()),y(r.value()),u.dp(6),paint(SMALL,INK));
        c.drawCircle(cx,cy,u.dp(12),paint(SMALL,CARD));
        c.drawCircle(cx,cy,u.dp(9),paint(SMALL,ACCENT));

        String val=Integer.toString(chosen.value());
        var tp=paint(13,ON_ACCENT,true);tp.setTextAlign(Paint.Align.CENTER);
        var tfm=tp.getFontMetrics();
        float pillW=tp.measureText(val)+u.dp(14);
        float pillH=(tfm.descent-tfm.ascent)+u.dp(6);
        float px=Math.max(left+pillW/2f,Math.min(getWidth()-u.dp(2)-pillW/2f,cx));
        float pyTop=cy-u.dp(15)-pillH;
        if(pyTop<u.dp(2))pyTop=Math.min(xAxisY-pillH,cy+u.dp(15));
        pillRect.set(px-pillW/2f,pyTop,px+pillW/2f,pyTop+pillH);
        c.drawRoundRect(pillRect,pillH/2f,pillH/2f,paint(13,ACCENT,true));
        tp=paint(13,ON_ACCENT,true);tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(val,px,pyTop+pillH/2f-(tfm.ascent+tfm.descent)/2f,tp);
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
