package dev.loor.night;

public final class ChestChecks {
    public static void main(String[] args){
        if(ChestFlow.consensus(new double[]{-3,-2,-1,1,2,3},6)!=0)throw new AssertionError("bias");
        if(ChestFlow.consensus(new double[]{-20,0,20},3)!=null)throw new AssertionError("discordance");
        if(ChestFlow.consensus(new double[]{2,2,2,100},4)!=2000)throw new AssertionError("outlier");
        int w=320,h=240;
        for(int rotation:new int[]{0,90,180,270}){
            ChestFlow flow=new ChestFlow(w,h,rotation);
            byte[] frame=new byte[w*h];
            if(flow.sample(frame,0)!=null||flow.sample(frame,100)!=null)throw new AssertionError();
            for(int i=0;i<20;i++){
                int delta=(rotation>=180?-1:1)*i;
                for(int k=0;k<w*h;k++){
                    int x=k%w-(rotation%180!=0?delta:0),y=k/w-(rotation%180==0?delta:0);
                    frame[k]=(byte)(110+40*Math.sin(x*.26)+40*Math.cos(y*.28)+i);
                }
                Integer v=flow.sample(frame,300+100*i);
                if(i>0&&(v==null||Math.abs(v-10000)>500))throw new AssertionError(rotation+" "+v);
            }
            if(flow.sample(frame,2500)!=null)throw new AssertionError("gap");
            flow.clear();
        }
        System.out.println("Camera flow passed all four orientations, brightness changes, darkness and gaps");
    }
}
