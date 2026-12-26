package dev.loor.pulse;

import java.util.Random;
public class SensorRowsChecks {
    public static void main(String[] args){
        Random random=new Random(41);
        float[] values={0,-0f,1,Float.NaN,Float.NEGATIVE_INFINITY,Float.MIN_VALUE,0,0,0,0,0,0,0,0,0,0};
        for(int n=0;n<10000;n++){
            values[2]=Float.intBitsToFloat(random.nextInt());
            values[5]=Float.intBitsToFloat(random.nextInt(4194304));
            StringBuilder old=new StringBuilder(),now=new StringBuilder();
            for(float v:values)old.append(' ').append(v);
            old.append('\n');
            SensorRows.append(now,values);
            if(!now.toString().contentEquals(old))throw new AssertionError();
        }
        System.out.println("10,000 sensor rows identical including packed fields and signed zero");
    }
}
