package dev.loor.night;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** One bar per second. Missing seconds leave a gap. */
final class WorkoutTrend extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] values=new float[WorkoutDisplay.WINDOW];
    private float peak;

    WorkoutTrend(Context context){super(context);}
    boolean update(WorkoutDisplay display,long now){
        peak=0;
        for(int i=0;i<values.length;i++){
            values[i]=display.point(i,now);
            if(values[i]>peak)peak=values[i];
        }
        invalidate();
        return peak>0;
    }
    @Override protected void onDraw(Canvas c){
        if(peak<=0)return;
        float step=getWidth()/(float)values.length;
        paint.setColor(NightUi.GLASS_INK);
        paint.setAlpha(70);
        c.drawLine(0,getHeight()-1,getWidth(),getHeight()-1,paint);
        paint.setColor(NightUi.SEGMENT);
        for(int i=0;i<values.length;i++){
            if(Float.isNaN(values[i]))continue;
            float height=Math.max(2,getHeight()*.85f*values[i]/peak);
            c.drawRect(step*i,getHeight()-height,step*(i+.78f),getHeight(),paint);
        }
    }
}
