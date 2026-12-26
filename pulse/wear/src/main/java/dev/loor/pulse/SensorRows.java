package dev.loor.pulse;

/** Preserve the wire representation including negative zero and subnormal sensor fields. */
final class SensorRows {
    static void append(StringBuilder row,float[] values){
        for(float v:values){
            if(Float.floatToRawIntBits(v)==0)row.append(" 0.0");
            else row.append(' ').append(v);
        }
        row.append('\n');
    }
}
