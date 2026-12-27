package dev.loor.brand;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Seven-segment digits, the readout both apps and the website share. Unlit segments stay faintly visible. */
public final class Digits extends View {
    private static final float[][] SEGMENTS={
        {10,4,50,4,42,13,18,13},{52,6,52,48,47,51,43,46,43,15},{52,54,52,96,43,87,43,56,47,51},
        {10,98,50,98,42,89,18,89},{8,54,13,51,17,56,17,87,8,96},{8,6,17,15,17,46,13,51,8,48},
        {15,51,20,46.5f,40,46.5f,45,51,40,55.5f,20,55.5f}};
    private static final int[] LIT={0x3f,0x06,0x5b,0x4f,0x66,0x6d,0x7d,0x07,0x7f,0x6f};
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path on=new Path(),off=new Path();
    private final int color,ghost,height;
    private String text="";
    private float width=1;

    public Digits(Context c,int color,int ghostAlpha,int heightPx){
        super(c);this.color=color;height=heightPx;
        ghost=(color&0xffffff)|ghostAlpha<<24;
        paint.setStrokeWidth(1.6f);paint.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    /** Digits, '-', '.', ':', '/' and spaces. */
    public void set(String value){
        if(value.equals(text))return;
        text=value;on.reset();off.reset();
        float x=0;
        for(char c:value.toCharArray()){
            if(c=='.'){on.addRect(x-3,89,x+6,98,Path.Direction.CW);x+=9;continue;}
            if(c==':'){on.addRect(x+6,28,x+15,37,Path.Direction.CW);on.addRect(x+6,67,x+15,76,Path.Direction.CW);x+=22;continue;}
            if(c=='/'){shape(on,new float[]{30,4,38,4,12,98,4,98},x);x+=44;continue;}
            int lit=c>='0'&&c<='9'?LIT[c-'0']:c=='-'?0x40:0;
            for(int i=0;i<7;i++)shape((lit>>i&1)!=0?on:off,SEGMENTS[i],x);
            x+=60;
        }
        width=x+14;requestLayout();invalidate();
    }
    private static void shape(Path path,float[] p,float x){
        path.moveTo(p[0]+x,p[1]);
        for(int i=2;i<p.length;i+=2)path.lineTo(p[i]+x,p[i+1]);
        path.close();
    }
    @Override protected void onMeasure(int w,int h){
        int wanted=Math.round(height*width/102);
        int across=resolveSize(wanted,w);
        // Shrink long values to fit rather than cutting a digit off.
        setMeasuredDimension(across,resolveSize(across<wanted?Math.round(across*102/width):height,h));
    }
    @Override protected void onDraw(Canvas c){
        float s=Math.min(getHeight()/102f,getWidth()/width);
        c.translate((getWidth()-width*s)/2,(getHeight()-102*s)/2);
        c.scale(s,s);c.skew(-.0875f,0);c.translate(12,0);
        paint.setStyle(Paint.Style.FILL);paint.setColor(ghost);c.drawPath(off,paint);
        paint.setColor(color);c.drawPath(on,paint);
        paint.setStyle(Paint.Style.STROKE);c.drawPath(on,paint);
    }
}
