package dev.loor.night;

public final class GlucoseChecks {
    public static void main(String[] args) {
        long at=1700000000123L;
        String[] expected={"\"fasting\"","\"before_meal\"","\"after_meal\"","\"bedtime\"","null"};
        for(Glucose.Timing context:Glucose.Timing.values()){
            for(String value:new String[]{"10","106","600"}){
                String json=new Glucose(at,value,context).json();
                String wanted="{\"kind\":\"glucose-v1\",\"at\":"+at+",\"mg_dl\":"+value+
                    ",\"when\":"+expected[context.ordinal()]+",\"source\":\"manual\"}";
                if(!json.equals(wanted))throw new AssertionError("Bad wire format");
            }
        }
        for(String bad:new String[]{null,"","9","601","-50","+45","12.5","10,5","1e2","12 mg/dL","4000000000"}){
            try{new Glucose(at,bad,Glucose.Timing.UNSURE);throw new AssertionError("Invalid input accepted");}
            catch(IllegalArgumentException expectedFailure){}
        }
        try{new Glucose(at,"100",null);throw new AssertionError("No timing chosen");}
        catch(IllegalArgumentException expectedFailure){}
        System.out.println("Glucose input and serialization checks passed");
    }
}
