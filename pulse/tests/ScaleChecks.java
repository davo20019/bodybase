package dev.loor.night;

import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

// Synthetic values and packet fixtures from renpho-escs20m (MIT, see app assets/notices).
public final class ScaleChecks {
    static byte[] hex(String s){return HexFormat.of().parseHex(s);}
    static void check(boolean b){if(!b)throw new AssertionError();}
    static byte[] frame(String s){
        byte[] buf=hex(s+"00");
        for(int k=0;k<buf.length-1;k++)buf[buf.length-1]+=buf[k];
        return buf;
    }
    public static void main(String[] args){
        check(QnScale.candidate("QN-Scale","FF:03:00:67:AA:03",null));
        check(QnScale.candidate(null,"FF:03:00:67:AA:03",hex("09e900000003aa670003ff")));
        check(!QnScale.candidate("Unknown","FF:03:00:67:AA:03",hex("09e900000003aa67000300")));
        for(int unit=1;unit<=2;unit++){
            QnScale scale=new QnScale(unit);
            for(int op=0;op<256;op++){
                byte[] unknown=frame(String.format("%02x05ff00",op));
                if(op!=0x21)check(scale.reply(unknown,0)==null);
                check(scale.finalWeight(unknown)==0);
            }
            byte[] request=hex("1211ff03aa670003ff030305000005074f");
            check(Arrays.equals(scale.reply(request,0),frame(unit==1?"1309ff0110000000":"1309ff0210000000")));
            check(scale.reply(request,0)==null);
            check(Arrays.equals(scale.reply(hex("140bff000001000000001f"),946656001000L),frame("2008ff01000000")));
            check(scale.reply(hex("2104ff24"),0)==null);
            check(scale.reply(hex("a10602fe01a8"),0)==null);
            check(scale.finalWeight(hex("100bff1522000000000051"))==0);
            check(scale.finalWeight(hex("100bff15811100000000c1"))==0);
            check(scale.finalWeight(hex("100bff15810101fc01f4a2"))==0);
            check(scale.finalWeight(frame("100bff00000101fc01f4"))==0);
            check(scale.finalWeight(frame("100bffffff0101fc01f4"))==0);
            check(scale.finalWeight(hex("100bff15810101fc01f4a3"))==5505);
            check(scale.finalWeight(hex("100bff15810101fc01f4a3"))==0);
            QnScale ext=new QnScale(unit);
            check(Arrays.equals(ext.reply(hex("2105ff0025"),0),hex("a00d02feffee0000000000029c")));
            check(ext.reply(hex("2105ff0025"),0)==null);
            check(ext.finalWeight(frame("100efffe001d47000000000000"))==0);
            check(ext.finalWeight(frame("100efffe011d47000000000000"))==0);
            check(ext.finalWeight(frame("100efffe021f7701f901f700d2"))==8055);
            check(ext.finalWeight(hex("100efffe021d4701f901f700d245"))==0);
        }
        check(QnScale.ask(0,100)&&QnScale.ask(8055,8356)&&QnScale.ask(8055,7754));
        check(!QnScale.ask(8055,8355)&&!QnScale.ask(8055,7755));
        check(new String(new QnScale.Reading(123,8055).payload(),StandardCharsets.UTF_8).equals(
            "{\"kind\":\"weight-v1\",\"at\":123,\"kg\":80.55,\"source\":\"RENPHO ES-CS20M\"}"));
        System.out.println("Scale checks passed");
    }
}
