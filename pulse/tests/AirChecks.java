package dev.loor.night;

import com.google.gson.*;
import java.math.BigInteger;
import java.nio.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static java.nio.charset.StandardCharsets.UTF_8;
import static dev.loor.night.Air11.*;

/** A synthetic SRP server with an independent verifier. No hardware, accounts or live data. */
public final class AirChecks implements Air11.Sink {
    private Air11 client=new Air11(this);
    private byte[] last,session;
    private Air11.Pair saved;
    private JsonObject sample;
    private JsonArray days;
    public void summary(JsonArray records,String message){days=records;}
    private boolean prompt,connected;

    public void send(byte[] frame){last=frame;}
    public void pin(){prompt=true;}
    public void ready(){connected=true;}
    public void verified(Air11.Pair pair){saved=pair;}
    public void data(JsonObject block){sample=block;}

    private JsonObject request(String name)throws Exception{
        byte[] body=Arrays.copyOfRange(last,16,last.length);
        int lane=ByteBuffer.wrap(last).order(ByteOrder.LITTLE_ENDIAN).getShort(4);
        check(lane==(session==null?0x393:0x397));
        if(session!=null)body=decrypt(session,body);
        JsonObject msg=JsonParser.parseString(new String(body,UTF_8)).getAsJsonObject();
        check(name.equals(msg.get("method").getAsString()));
        return msg.getAsJsonObject("params");
    }
    private void receive(String text)throws Exception{
        byte[] body=text.getBytes(UTF_8);
        byte[] f=session==null?frame(0x392,body):frame(0x396,encrypt(session,body));
        for(int off=0;off<f.length;off+=17)
            client.feed(Arrays.copyOfRange(f,off,Math.min(f.length,off+17)));
    }
    private void result(int id,String fields)throws Exception{
        receive("{\"jsonrpc\":\"2.0\",\"id\":"+id+",\"result\":{"+fields+"}}");
    }
    private static byte[] padded(BigInteger v){return decode(String.format("%0512x",v));}
    private void pair(boolean valid)throws Exception{
        client.begin(null);
        var param=request("StartKeyExchange");
        BigInteger N=Air11.N, g=BigInteger.TWO;
        byte[] A=decode(param.get("clientPk").getAsString()), salt=bytes(16),pin="0123".getBytes(UTF_8);
        BigInteger v=g.modPow(new BigInteger(1,hash(salt,hash(pin))),N);
        BigInteger k=new BigInteger(1,hash(padded(N),padded(g))),b=new BigInteger(1,bytes(32));
        byte[] B=padded(k.multiply(v).add(g.modPow(b,N)).mod(N));
        result(1,"\"serverPk\":\""+hex(B)+"\",\"salt\":\""+hex(salt)+"\"");
        check(prompt && saved==null);
        client.confirm(pin);
        byte[] m1=decode(request("ConfirmKeyExchange").get("clientConfirmation").getAsString());
        BigInteger u=new BigInteger(1,hash(A,B));
        byte[] K=hash(padded(new BigInteger(1,A).multiply(v.modPow(u,N)).modPow(b,N)));
        byte[] xor=hash(padded(N)),gg=hash(padded(g));
        for(int i=0;i<gg.length;i++)xor[i]^=gg[i];
        check(Arrays.equals(m1,hash(xor,salt,A,B,K)));
        byte[] m2=hash(A,m1,K),nonce=bytes(32);
        if(!valid)m2[0]^=1;
        try{
            result(2,"\"clientId\":\"fixture\",\"serverConfirmation\":\""+hex(m2)+"\",\"nonce\":\""+hex(nonce)+"\"");
        }catch(IllegalArgumentException e){if(valid)throw e;check(saved==null);return;}
        check(valid&&Arrays.equals(saved.key,K));session=hash(K,nonce);
        stream();
    }
    private void reconnect()throws Exception{
        session=null;connected=false;prompt=false;sample=null;
        client=new Air11(this);client.begin(saved);
        check(request("RequestSession").get("clientId").getAsString().equals("fixture"));
        byte[] challenge=bytes(32),nonce=bytes(32);
        result(1,"\"challenge\":\""+hex(challenge)+"\",\"nonce\":\""+hex(nonce)+"\"");
        Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(saved.key,"HmacSHA256"));
        check(request("CheckSessionIntegrity").get("response").getAsString().equals(hex(m.doFinal(challenge))));
        result(2,"");check(!prompt);session=hash(saved.key,nonce);stream();
    }
    private void stream()throws Exception{
        check(request("StartStream").getAsJsonArray("dataIds").size()==8);
        result(3,"\"streamId\":7");
        check(connected);
        receive("{\"method\":\"StreamData\",\"params\":{\"streamId\":7,\"startTime\":\"2026-01-01T00:00:00Z\",\"intervalMs\":200,"
            +"\"data\":[{\"PatientFlow\":[0.1,null,-0.1]},{\"Leak\":[1,2,3]},{\"Unknown\":[22]}]}}");
        check(!sample.has("Unknown")&&sample.getAsJsonArray("PatientFlow").get(1).isJsonNull());
        check(sample.get("device_ms").getAsLong()==1767225600000L);
    }
    private void daily()throws Exception{
        client.readSummary();
        var addr=request("StartSpool").getAsJsonObject("spoolAddress");
        check(addr.size()==1&&addr.getAsJsonObject("Summary").has("fromDateTime"));
        result(4,"\"spoolId\":12");
        check(request("PullSpoolFragments").get("spoolId").getAsInt()==12);
        result(5,"\"spoolId\":12");
        JsonObject message=new JsonObject();
        message.addProperty("method","SpoolFragment");
        message.add("params",AirSummaryChecks.packet(AirSummaryChecks.fixture(System.currentTimeMillis()),0,true));
        receive(message.toString());
        check(days.size()==1&&days.get(0).getAsJsonObject().get("ahi_x100").getAsInt()==245);
    }
    public static void main(String[] args)throws Exception{
        new AirChecks().pair(false);
        AirChecks fixture=new AirChecks();
        fixture.pair(true);fixture.reconnect();fixture.daily();
        byte[] corrupt=frame(0x392,new byte[10]);corrupt[18]=1;
        try{fixture.client.feed(corrupt);throw new AssertionError();}catch(IllegalArgumentException expected){}
        System.out.println("Air11 simulated pairing, bad proof, reconnect, stream, filtering, CRC OK");
    }
}
