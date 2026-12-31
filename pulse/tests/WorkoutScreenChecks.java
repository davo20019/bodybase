package dev.loor.pulse;

import java.io.*;
import java.nio.charset.StandardCharsets;

public final class WorkoutScreenChecks {
    static WorkoutScreen decode(String payload)throws IOException{
        return WorkoutScreen.read(new ByteArrayInputStream(((char)payload.length()+payload).getBytes(StandardCharsets.US_ASCII)),500);
    }
    public static void main(String[] args)throws IOException{
        assert WorkoutScreen.offset(20000,20100,16050)==-4000;
        assert WorkoutScreen.offset(20000,20100,23050)==3000;
        assert WorkoutScreen.offset(20000,22500,17000)==0;
        assert WorkoutScreen.offset(20000,20100,99999)==0;
        var view=decode("bike|61|Recording|130 W / 75 rpm");
        assert view.machine().equals("Indoor bike") && view.detail(600,true).equals("130 W · 75 rpm");
        assert view.status(600,false).equals("Reconnecting");
        assert view.detail(5501,true).equals("Reconnecting");
        assert decode("treadmill|9|Recording|6.8 km/h / 2.5%").elapsed()==9;
        assert decode("rower|100|Paused|").detail(600,true).equals("Paused");
        assert decode("elliptical|10|Recording|28 spm").machine().equals("Elliptical");
        assert decode("bike|61|Recovery|").detail(600,true).equals("Recovery");
        assert decode("bike|43201|Recording|")==null;
        assert decode("bike|61|Recording|bad\ntext")==null;
        assert decode("bike|61|Unexpected|")==null;
        assert decode("none|0|Paused|")==null;
        assert WorkoutScreen.clock(3661).equals("1:01:01");
        try{WorkoutScreen.read(new ByteArrayInputStream(new byte[]{5,1}),0);throw new AssertionError();}
        catch(EOFException expected){}
    }
}
