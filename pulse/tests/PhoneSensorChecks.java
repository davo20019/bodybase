package dev.loor.night;

public class PhoneSensorChecks {
    public static void main(String[] args){
        assert FitnessData.heartRate(new byte[]{0,95})==95;
        assert FitnessData.heartRate(new byte[]{7,(byte)170,0})==170;
        assert FitnessData.heartRate(new byte[]{4,95})==null;
        assert FitnessData.heartRate(new byte[]{1,95})==null;
        assert FitnessData.heartRate(new byte[]{1,5,1})==null;
        assert FitnessData.heartRate(null)==null;
        assert java.util.Arrays.equals(FitnessData.rrTicks(new byte[]{22,75,0,4,1,3}),new int[]{1024,769});
        assert java.util.Arrays.equals(FitnessData.rrTicks(new byte[]{31,75,0,21,0,0,2}),new int[]{512});
        for(byte[] pkt:new byte[][]{null,{0,75},{20,75,0,4},{31,75},{16,75,1},{16,75,0,0}})
            assert FitnessData.rrTicks(pkt).length==0;
        assert WorkoutPulse.sensorType("Polar H10 SIMULATED").equals("polar_h10");
        assert WorkoutPulse.sensorType("Other SIMULATED").equals("bluetooth");
        assert WorkoutPulse.sensorType(null).equals("bluetooth");
        var strap=new WorkoutPulse("polar_h10",123,6000);
        var watch=new WorkoutPulse("watch",124,10000);
        assert WorkoutPulse.select(11000,strap,watch)==strap;
        assert WorkoutPulse.select(11001,strap,watch)==watch;
        assert WorkoutPulse.select(11001,null,watch)==watch;
        assert WorkoutPulse.select(15001,strap,watch)==null;
        assert WorkoutPulse.select(5900,strap,watch)==null;
        assert WorkoutPulse.select(12000,new WorkoutPulse("polar_h10",125,11900),watch).at()==11900;
        var sample=new FitnessData.Sample();
        sample.vendor=new byte[]{0,10,(byte)255};
        assert sample.row(1).endsWith(",\"000aff\"]");
    }
}
