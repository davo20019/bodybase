package dev.loor.night;

import java.util.Arrays;

/** Vertical optical velocity, in thousandths of a preview pixel per second.
 * NV21 is in sensor orientation. Only the previous Y plane lives between frames.
 * A horizontal and vertical fit with a luminance bias rejects lighting drift. */
final class ChestFlow {
    private final int w,h,rotation;
    private final byte[] prev;
    private long last=-1;
    ChestFlow(int w,int h,int rotation){
        this.w=w;this.h=h;this.rotation=rotation;
        prev=new byte[w*h];
    }
    void clear(){Arrays.fill(prev,(byte)0);last=-1;}
    Integer sample(byte[] y,long ms){
        long dt=ms-last;
        if(last>=0&&dt<65)return null;
        Integer result=null;
        if(last>=0&&dt<=220){
            double[] speeds=new double[6];
            int n=0;
            // Six independent patches in the central 70% wide, middle 50% high guide.
            for(int j=0;j<2;j++)for(int i=0;i<3;i++){
                double a=.15+i*.70/3,b=.25+j*.25;
                double v=patch(y,a,a+.70/3,b,b+.25);
                if(Double.isFinite(v))speeds[n++]=v*1000/dt;
            }
            result=consensus(speeds,n);
        }
        System.arraycopy(y,0,prev,0,prev.length);last=ms;
        return result;
    }
    // A true median avoids upward bias with an even number of tracked patches.
    // Require a majority and at least three patches near the same velocity.
    static Integer consensus(double[] speeds,int n){
        if(n<3)return null;
        Arrays.sort(speeds,0,n);
        double v=(speeds[(n-1)/2]+speeds[n/2])*.5;
        if(Math.abs(v)>=24)return null;
        int agree=0;
        for(int i=0;i<n;i++)if(Math.abs(speeds[i]-v)<6)agree++;
        if(agree<3||2*agree<=n)return null;
        return (int)Math.round(1000*v);
    }
    private double patch(byte[] y,double l,double r,double t,double b){
        boolean side=rotation==90||rotation==270;
        int x0=(int)(w*(side?(rotation==90?t:1-b):l));
        int x1=(int)(w*(side?(rotation==90?b:1-t):r));
        int y0=(int)(h*(side?l:(rotation==0?t:1-b)));
        int y1=(int)(h*(side?r:(rotation==0?b:1-t)));
        double xx=0,yy=0,xy=0,xt=0,yt=0,sx=0,sy=0,st=0,lum=0,err=0,n=0;
        for(int row=y0;row<y1;row+=2)for(int col=x0;col<x1;col+=2){
            int k=row*w+col;
            double dx=((prev[k+1]&255)-(prev[k-1]&255)+(y[k+1]&255)-(y[k-1]&255))*.25;
            double dy=((prev[k+w]&255)-(prev[k-w]&255)+(y[k+w]&255)-(y[k-w]&255))*.25;
            double d=(prev[k]&255)-(y[k]&255);
            sx+=dx;sy+=dy;st+=d;lum+=y[k]&255;err+=d*d;n++;
            xx+=dx*dx;yy+=dy*dy;xy+=dx*dy;xt+=dx*d;yt+=dy*d;
        }
        if(lum/n<30||lum/n>231||err/n>550)return Double.NaN;
        xx-=sx*sx/n;yy-=sy*sy/n;xy-=sx*sy/n;xt-=sx*st/n;yt-=sy*st/n;
        double det=xx*yy-xy*xy;
        if(det<2*n*(xx+yy)+1)return Double.NaN;
        double velocity=(side?xt*yy-yt*xy:yt*xx-xt*xy)/det;
        return rotation==270||rotation==180?-velocity:velocity;
    }
}
