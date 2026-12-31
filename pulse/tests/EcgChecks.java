package dev.loor.pulse;

public class EcgChecks {
    public static void main(String[] args){
        String key="a".repeat(64);
        long now=Long.parseLong(args[0]);
        String[] cmd=NightCommand.verifyCuff(args[1],key,now,0);
        assert cmd!=null&&cmd[1].equals("ecg");
        assert NightCommand.verifyCuff(args[2],key,now,0)[1].equals("test");
        assert NightCommand.verifyCuff(args[2].replace("/test/","/ecg/"),key,now,0)==null;
        assert NightCommand.verifyCuff(args[1],key,now,now)==null;
        assert NightCommand.verifyCuff(args[1],key,now+46000,0)==null;
        assert NightCommand.verifyWorkout(args[1],key,now,0)==null;
        assert EcgContact.validRequest(cmd[2],now,now,now+119999);
        assert !EcgContact.validRequest(cmd[2],now,now,now+120000);
        assert !EcgContact.validRequest(cmd[2],now,now+1,now+2);
        for(int i=3;i<args.length;i++){
            assert NightCommand.verifyInvestigation(args[i],key,now,0)!=null;
            assert NightCommand.verifyCuff(args[i],key,now,0)==null;
            assert NightCommand.verifyInvestigation(args[i],key,now,now)==null;
            assert NightCommand.verifyInvestigation(args[i],key,now+46000,0)==null;
        }
        EcgContact c=new EcgContact();
        for(long t=0;t<200;t+=20)assert !c.accept(t,0);
        assert !c.accept(200,1);
        assert !c.accept(220,0);
        for(long t=400;t<600;t+=20){
            assert !c.accept(t,0);
            for(int i=1;i<10;i++)assert !c.accept(t,-1);
        }
        assert !c.started()&&c.accept(600,0)&&c.started();
        for(int i=1;i<499;i++)assert !c.accept(600+20*i,0);
        assert !c.enough();
        assert !c.accept(10580,0)&&c.enough();
    }
}
