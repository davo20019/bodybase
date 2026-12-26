package dev.loor.night;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.util.Random;

/** A static twilight lake. Render only when the view changes size. */
final class NightSky extends View {
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random noise=new Random();
    private final Path path=new Path();
    NightSky(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
    private void ink(int color){p.setShader(null);p.setColor(color);}
    private void fade(float start,float end,int... colors){
        p.setColor(Color.WHITE);
        p.setShader(new LinearGradient(0,start,0,end,colors,null,Shader.TileMode.CLAMP));
    }
    private void ridge(Canvas c,float[] y,int fill,boolean trees){
        path.reset();path.moveTo(0,166);
        for(int i=0;i<=420;i++){
            float k=i*(y.length-1)/420f;
            float h=y[(int)k]+(y[Math.min(y.length-1,(int)k+1)]-y[(int)k])*(k-(int)k)
                +(float)(Math.sin(i*.23)+.55*Math.sin(i*.64))*.67f+noise.nextFloat()*1.2f;
            path.lineTo(i,h);
            if(trees&&i%2==0)pine(c,i,h+1,2+noise.nextFloat()*6,fill);
        }
        path.lineTo(420,166);path.close();ink(fill);c.drawPath(path,p);
    }
    private void pine(Canvas c,float x,float y,float h,int color){
        ink(color);c.drawRect(x-h*.012f,y-h,x+h*.012f,y,p);
        for(int i=1;i<=15;i++){
            float z=i/16f,w=h*z*(.09f+.08f*noise.nextFloat());
            float cy=y-h+z*h*.92f;
            c.drawLine(x,cy-h*.11f,x-w,cy,p);
            c.drawLine(x,cy-h*.11f,x+w,cy,p);
            c.drawLine(x-w*.72f,cy-h*.035f,x+w*.72f,cy-h*.035f,p);
        }
    }
    @Override protected void onDraw(Canvas c){
        noise.setSeed(3240);c.save();
        float w=getWidth()/420f,h=getHeight()/218f;
        c.scale(w,h);
        fade(0,155,0xff09121e,0xff142641,0xff28516d,0xff71b7bc);c.drawRect(0,0,420,156,p);
        p.setShader(new RadialGradient(210,73,98,new int[]{0x825deddb,0x343ddacc,0x0022d0ba},null,Shader.TileMode.CLAMP));
        c.drawCircle(210,73,98,p);
        for(int i=0;i<153;i++){
            float x=noise.nextFloat()*420,y=noise.nextFloat()*129;
            if(Math.hypot(x-210,y-74)<33)continue;
            ink(Color.argb(45+noise.nextInt(171),208,248,255));
            c.drawCircle(x,y,.25f+noise.nextFloat()*.68f,p);
            if(i%14==0){c.drawRect(x-.34f,y-2.4f,x+.34f,y+2.4f,p);c.drawRect(x-1.9f,y-.31f,x+1.9f,y+.31f,p);}
        }
        c.save();c.scale(Math.min(1,h/w),Math.min(1,w/h),210,72);
        path.reset();path.addCircle(210,72,29,Path.Direction.CW);
        Path cut=new Path();cut.addCircle(222,62,27,Path.Direction.CW);
        path.op(cut,Path.Op.DIFFERENCE);fade(43,101,0xfff8fff1,0xffb6fce7);c.drawPath(path,p);
        ink(0xffbcfaec);c.drawCircle(219,70,1.55f,p);c.drawCircle(235,54,1.2f,p);
        c.restore();
        p.setShader(new LinearGradient(300,59,350,32,0xddc6fff8,0x00b0dcfe,Shader.TileMode.CLAMP));
        p.setStrokeWidth(.85f);c.drawLine(300,59,350,32,p);
        ridge(c,new float[]{100,111,101,90,107,116,123,118,132,124,109,96,115,100,91,105,113},0xff345f79,false);
        ridge(c,new float[]{94,103,119,113,123,128,140,142,133,129,118,122,104,109,89},0xff24445f,false);
        p.setStrokeWidth(.8f);
        ridge(c,new float[]{118,114,121,130,140,144,151,151,142,139,127,124,114,121},0xff16374d,true);
        fade(155,218,0xff397483,0xff18394e,0xff09121e);
        c.drawRect(0,155,420,218,p);
        for(int i=0;i<300;i++){
            float y=156+noise.nextFloat()*58,x=noise.nextFloat()*420;
            ink(0x303bafbc);c.drawRect(x,y,x+noise.nextFloat()*16,y+.6f,p);
        }
        for(int i=0;i<70;i++){
            float z=noise.nextFloat(),x=210+(noise.nextFloat()-.5f)*(14+z*56);
            ink(Color.argb((int)(160*(1-z)),162,255,224));
            c.drawRect(x-4,155+z*52,x+noise.nextFloat()*12,156+z*52,p);
        }
        for(int side=0;side<2;side++){
            c.save();if(side==1)c.scale(-1,1,210,0);
            for(int x=0;x<164;x+=2){
                float depth=1-x/164f,y=156+depth*(side==0?26:21)+2*(float)Math.sin(x*.08);
                ink(0xff0b2130);c.drawRect(x,y-34*depth,x+3,y,p);
                pine(c,x,y-13*depth,depth*(41+noise.nextFloat()*34)+3,0xff0b2130);
            }
            for(int x=-2;x<119;x+=5){
                float depth=1-x/119f,y=218-depth*9;
                ink(0xff091622);c.drawRect(x,y-depth*53,x+6,218,p);
                p.setStrokeWidth(1.4f);
                pine(c,x,y-29*depth,depth*(63+noise.nextFloat()*61)+8,0xff091622);
                p.setStrokeWidth(.8f);
            }
            c.restore();
        }
        fade(168,218,0x0009121e,0xff09121e);c.drawRect(0,168,420,218,p);c.restore();
    }
}
