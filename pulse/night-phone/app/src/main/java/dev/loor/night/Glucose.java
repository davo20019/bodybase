package dev.loor.night;

/** The confirmation and the upload use the same immutable entry. */
final class Glucose {
    enum Timing {
        FASTING("Fasting","fasting"),
        BEFORE("Before eating","before_meal"),
        AFTER("After eating","after_meal"),
        BEDTIME("Bedtime","bedtime"),
        UNSURE("Not sure",null);

        final String label, wire;
        Timing(String label,String wire){this.label=label;this.wire=wire;}
    }
    final long at;
    final int value;
    final Timing timing;

    static int parse(String input){
        if(input==null||!input.matches("[0-9]+"))throw new IllegalArgumentException();
        int n=Integer.parseInt(input);
        if(n<10||n>600)throw new IllegalArgumentException();
        return n;
    }

    Glucose(long at,String input,Timing timing){
        if(timing==null||at<=0||at>253402300799999L)throw new IllegalArgumentException();
        this.at=at;value=parse(input);this.timing=timing;
    }

    String json(){
        String when=timing.wire==null?"null":"\""+timing.wire+"\"";
        return "{\"kind\":\"glucose-v1\",\"at\":"+at+",\"mg_dl\":"+value+
            ",\"when\":"+when+",\"source\":\"manual\"}";
    }
}
