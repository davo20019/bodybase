package dev.loor.pulse;
public final class ControlChecks {
    public static void main(String[] args){
        String uri=args[0],token="a".repeat(64);
        long t=1800000000000L;
        if(NightCommand.verify(uri,token,t,0)==null ||
            NightCommand.verify(uri,token,t,t)!=null ||
            NightCommand.verify(uri,token,t+46000,0)!=null ||
            NightCommand.verify(uri.replace("/start/","/stop/"),token,t,0)!=null ||
            NightCommand.verify(uri,"",t,0)!=null)throw new AssertionError();
        System.out.println("Signed ticket and rejection checks passed");
    }
}
