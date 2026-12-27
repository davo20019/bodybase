package dev.loor.night;

import com.google.gson.*;
import java.math.BigInteger;
import java.nio.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.CRC32;
import javax.crypto.*;
import javax.crypto.spec.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Air11 interoperability. Only owner-authorized pairing, session resume live telemetry and read-only daily summaries.
 * See pulse/BUILD.md for protocol references. No general purpose RPC entry point. */
final class Air11 {
    static final UUID SERVICE=UUID.fromString("0000fd56-0000-1000-8000-00805f9b34fb"),
        TX=UUID.fromString("a6220002-35f1-4b20-afae-cb089d2044aa"),
        RX=UUID.fromString("a6220003-35f1-4b20-afae-cb089d2044aa");
    static final String[] SIGNALS={"PatientFlow","MaskPressure","Leak","_RR2","_TD2","_MV2","SnoreIndex","FlowLimitation"};
    private static final SecureRandom RANDOM=new SecureRandom();
    static final BigInteger N=new BigInteger("AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050A37329CBB4A099ED8193E0757767A13DD52312AB4B03310DCD7F48A9DA04FD50E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B855F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773BCA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB694B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73",16), G=BigInteger.valueOf(2);
    private static final int SYNC=0xcafebabe;
    static void check(boolean ok){if(!ok)throw new IllegalArgumentException();}
    static byte[] bytes(int size){byte[] b=new byte[size];RANDOM.nextBytes(b);return b;}
    static String hex(byte[] b){
        String digits="0123456789abcdef";
        StringBuilder s=new StringBuilder();
        for(byte v:b)s.append(digits.charAt((v&255)>>4)).append(digits.charAt(v&15));
        return s.toString();
    }
    static byte[] decode(String s){
        check(s.length()%2==0 && s.matches("[a-fA-F0-9]{2,512}"));
        byte[] b=new byte[s.length()/2];
        for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16);
        return b;
    }
    private static byte[] pad(BigInteger n){
        check(n.signum()>0 && n.bitLength()<=2048);
        byte[] raw=n.toByteArray(),p=new byte[256];
        int len=Math.min(256,raw.length);
        System.arraycopy(raw,raw.length-len,p,256-len,len);
        return p;
    }
    static byte[] hash(byte[]... parts)throws GeneralSecurityException{
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        for(byte[] p:parts)md.update(p);
        return md.digest();
    }

    static final class Pair {
        final String id;
        final byte[] key;
        Pair(String id,byte[] key){
            check(!id.isEmpty() && id.length()<=256 && key.length==32);
            this.id=id;this.key=key;
        }
    }
    private Pair pair;
    private BigInteger a;
    private byte[] key,proof,session,nonce;
    private int step,stream=-1;
    private boolean resumed;
    private AirSummary summary;
    private boolean summaryOnly;
    void summaryOnly(){check(step==0);summaryOnly=true;}
    void readSummary()throws Exception{
        check(summary==null&&session!=null&&resumed);
        summary=new AirSummary(System.currentTimeMillis());
        request("StartSpool",summary.start());
    }
    void cancelSummary(){summary=null;}
    private void summaryError(String text){
        summary=null;sink.summary(null,text);
    }
    private void fragment(JsonObject p){
        if(summary==null)return;
        try{
            if("ERROR_DATA_UNAVAILABLE".equals(p.get("status").getAsString())){
                summaryError("No summary available yet");return;
            }
            if(!summary.fragment(p))return;
            if(!summary.done()){request("StartSpool",summary.start());return;}
            JsonArray days=summary.records();
            summary=null;
            sink.summary(days,days.size()==0?"No completed therapy days yet":"Summary received");
        }catch(Exception e){summaryError("Incomplete or unrecognized summary · Try again later");}
    }
    private final ByteBuffer buffer=ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN);
    interface Sink {
        void send(byte[] frame);
        void pin();
        void verified(Pair pair)throws Exception;
        void ready();
        void summary(JsonArray days,String message);
        void data(JsonObject block)throws Exception;
    }
    private final Sink sink;
    Air11(Sink sink){this.sink=sink;}
    private static int crc(byte[] b,int off,int len){
        CRC32 v=new CRC32();v.update(b,off,len);return (int)v.getValue();
    }
    static byte[] frame(int lane,byte[] payload){
        check(payload.length<=7682);
        ByteBuffer b=ByteBuffer.allocate(16+payload.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(SYNC).putShort((short)lane).putShort((short)payload.length);
        b.putInt(crc(payload,0,payload.length)).putInt(crc(b.array(),4,8)).put(payload);
        return b.array();
    }
    void feed(byte[] part)throws Exception{
        buffer.put(part).flip();
        while(buffer.remaining()>=16){
            int pos=buffer.position();
            check(buffer.getInt()==SYNC);
            int lane=buffer.getShort()&65535,len=buffer.getShort()&65535,bodyCrc=buffer.getInt();
            check(len<=7682 && buffer.getInt()==crc(buffer.array(),pos+4,8));
            if(buffer.remaining()<len){buffer.position(pos);break;}
            byte[] data=new byte[len];buffer.get(data);
            check(bodyCrc==crc(data,0,len));
            if(lane==0x392||lane==0x396){
                if(lane==0x396){check(session!=null);data=decrypt(session,data);}
                answer(lane,JsonParser.parseString(new String(data,UTF_8)).getAsJsonObject());
            }
        }
        buffer.compact();
    }
    static byte[] encrypt(byte[] session,byte[] plain)throws Exception{
        Cipher c=Cipher.getInstance("AES/CBC/NoPadding");
        byte[] iv=bytes(16);
        c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(session,"AES"),new IvParameterSpec(iv));
        ByteBuffer b=ByteBuffer.allocate((plain.length+17)&~15).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short)plain.length).put(plain);
        return ByteBuffer.allocate(16+b.capacity()).put(iv).put(c.doFinal(b.array())).array();
    }
    static byte[] decrypt(byte[] session,byte[] input)throws Exception{
        check(input.length>=32 && input.length%16==0);
        Cipher c=Cipher.getInstance("AES/CBC/NoPadding");
        c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(session,"AES"),new IvParameterSpec(input,0,16));
        ByteBuffer b=ByteBuffer.wrap(c.doFinal(input,16,input.length-16)).order(ByteOrder.LITTLE_ENDIAN);
        int len=b.getShort()&65535;check(len<=b.remaining());
        byte[] out=new byte[len];b.get(out);return out;
    }
    private void request(String name,JsonObject args)throws Exception{
        boolean application="StartStream".equals(name)||"StartSpool".equals(name)||"PullSpoolFragments".equals(name);
        JsonObject o=new JsonObject();
        o.addProperty("jsonrpc",application?"1.0":"2.0");o.addProperty("method",name);
        o.addProperty("id",++step);o.add("params",args);
        byte[] p=o.toString().getBytes(UTF_8);
        sink.send(frame(application?0x397:0x393,application?encrypt(session,p):p));
    }
    private void security(String method,String field,String value)throws Exception{
        JsonObject params=new JsonObject();params.addProperty(field,value);
        request(method,params);
    }
    void begin(Pair saved)throws Exception{
        check(step==0);
        resumed=saved!=null;check(!summaryOnly||resumed);
        if(resumed){
            pair=saved;key=pair.key;
            security("RequestSession","clientId",pair.id);
        }else{
            a=new BigInteger(1,bytes(32));check(a.signum()!=0);
            security("StartKeyExchange","clientPk",hex(pad(G.modPow(a,N))));
        }
    }
    private byte[] salt,serverPk;
    void confirm(byte[] pin)throws Exception{
        check(step==1 && !resumed && salt!=null && pin.length==4);
        for(byte d:pin)check(d>='0' && d<='9');
        // Air11's SRP-6a profile uses a zero-length identity and a raw PIN digest.
        byte[] A=pad(G.modPow(a,N)),B=pad(new BigInteger(1,serverPk));
        BigInteger k=new BigInteger(1,hash(pad(N),pad(G)));
        BigInteger x=new BigInteger(1,hash(salt,hash(pin)));
        BigInteger u=new BigInteger(1,hash(A,B));
        check(u.signum()!=0);
        BigInteger base=new BigInteger(1,B).subtract(k.multiply(G.modPow(x,N))).mod(N);
        key=hash(pad(base.modPow(a.add(u.multiply(x)),N)));
        byte[] group=hash(pad(N)),g=hash(pad(G));
        for(int i=0;i<group.length;i++)group[i]^=g[i];
        byte[] m1=hash(group,salt,A,B,key);
        proof=hash(A,m1,key);a=null;
        security("ConfirmKeyExchange","clientConfirmation",hex(m1));
    }
    private void subscribe(int count)throws Exception{
        JsonArray signals=new JsonArray();
        for(int i=0;i<count;i++)signals.add(SIGNALS[i]);
        JsonObject params=new JsonObject();params.add("dataIds",signals);
        params.addProperty("sampleIntervalMs",200);params.addProperty("reportIntervalMs",1000);
        request("StartStream",params);
    }
    private void answer(int lane,JsonObject msg)throws Exception{
        if(msg.has("method")){
            if(lane==0x396&&"SpoolFragment".equals(msg.get("method").getAsString())){
                fragment(msg.getAsJsonObject("params"));return;
            }
            if(lane==0x396 && stream>=0 && "StreamData".equals(msg.get("method").getAsString())){
                JsonObject p=msg.getAsJsonObject("params");
                if(p.get("streamId").getAsInt()==stream)sink.data(block(p));
            }
            return;
        }
        if(lane==0x396&&step>2&&(summaryOnly||stream>=0)){
            if(summary==null||msg.get("id").getAsInt()!=step)return;
            if(msg.has("error")&&!msg.get("error").isJsonNull()){
                summaryError("Air11 declined the summary request");return;
            }
            try{
                JsonObject pull=summary.response(msg.getAsJsonObject("result"));
                if(pull!=null)request("PullSpoolFragments",pull);
            }catch(Exception e){summaryError("Unexpected summary response");}
            return;
        }
        check(step>0 && msg.get("id").getAsInt()==step && lane==(step<=2?0x392:0x396));
        if(msg.has("error")&&!msg.get("error").isJsonNull()){
            if(step==3){subscribe(2);return;}
            throw new IllegalArgumentException();
        }
        JsonObject result=msg.getAsJsonObject("result");
        if(step==1){
            if(resumed){
                nonce=decode(result.get("nonce").getAsString());
                byte[] challenge=decode(result.get("challenge").getAsString());
                check(nonce.length==32 && challenge.length>=16);
                Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(key,"HmacSHA256"));
                security("CheckSessionIntegrity","response",hex(m.doFinal(challenge)));
            }else{
                salt=decode(result.get("salt").getAsString());
                serverPk=decode(result.get("serverPk").getAsString());
                BigInteger pk=new BigInteger(1,serverPk);
                check(pk.signum()>0 && pk.compareTo(N)<0 && salt.length>=8);
                sink.pin();
            }
        }else if(step==2){
            if(!resumed){
                check(MessageDigest.isEqual(proof,decode(result.get("serverConfirmation").getAsString())));
                nonce=decode(result.get("nonce").getAsString());check(nonce.length==32);
                pair=new Pair(result.get("clientId").getAsString(),key);
                sink.verified(pair);
            }
            session=hash(key,nonce);
            if(summaryOnly)readSummary();else subscribe(SIGNALS.length);
        }else{
            stream=result.get("streamId").getAsInt();check(stream>=0);sink.ready();
        }
    }
    static JsonObject block(JsonObject p){
        long at=Instant.parse(p.get("startTime").getAsString()).toEpochMilli();
        int ms=p.get("intervalMs").getAsInt();check(ms==200);
        JsonObject row=new JsonObject();int n=0;
        for(JsonElement entry:p.getAsJsonArray("data")){
            JsonObject channels=entry.getAsJsonObject();
            for(String s:SIGNALS)if(channels.has(s)){
                JsonArray samples=channels.getAsJsonArray(s);
                check(samples.size()>0&&samples.size()<=5&&(n==0||n==samples.size())&&!row.has(s));
                n=samples.size();
                for(JsonElement e:samples)if(!e.isJsonNull())
                    check(e.isJsonPrimitive()&&e.getAsJsonPrimitive().isNumber()&&Double.isFinite(e.getAsDouble()));
                row.add(s,samples);
            }
        }
        check(n>0);
        row.addProperty("device_ms",at);row.addProperty("interval_ms",ms);
        return row;
    }
}
