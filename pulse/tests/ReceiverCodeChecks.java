package dev.loor.night;

public final class ReceiverCodeChecks {
    public static void main(String[] args)throws Exception{
        assert ReceiverCode.parse(args[0]).host().equals("10.0.0.5");
        for(String bad:new String[]{"127.0.0.1","localhost","10.0.0.256","172.32.0.1","10.1.2.03","::1","8.8.8.8"})
            assert !ReceiverCode.privateAddress(bad);
        for(String bad:new String[]{args[0]+"\nextra",args[0].replace("pair-v1","pair-v2"),"bodybase-pair-v1\n10.0.0.5\nAA=="}){
            try{ReceiverCode.parse(bad);throw new AssertionError();}catch(Exception expected){}
        }
    }
}
