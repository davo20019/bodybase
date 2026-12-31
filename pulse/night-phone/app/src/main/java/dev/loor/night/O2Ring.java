package dev.loor.night;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.function.IntConsumer;

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;

/** Wellue T8520 (OxyII). Based on github.com/nglessner/o2ring-s-protocol
 * (MIT, see assets/notices/o2ring-s-protocol-MIT.txt). One request at a time. */
final class O2Ring implements RingSession {
    static final DeviceProfile DEVICE=DeviceProfile.get("o2ring");
    static final UUID SERVICE=DEVICE.service();
    static final UUID WRITE=UUID.fromString("e8fb0002-a14b-98f9-831b-4e2941d01248");
    static final UUID NOTIFY=DEVICE.data();
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("uuuuMMddHHmmss",Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT);

    static boolean candidate(String name,boolean service,boolean manufacturer){
        String s=name==null?"":name.toUpperCase(Locale.ROOT);
        return service||manufacturer||DEVICE.matchesPrefix(s);
    }

    private static byte crc(byte[] bytes,int n){
        int c=0;
        for(int i=0;i<n;i++){
            c^=bytes[i]&255;
            for(int j=0;j<8;j++)c=((c<<1)^((c&128)==0?0:7))&255;
        }
        return (byte)c;
    }

    static byte[] frame(int cmd,int seq,int flag,byte[] payload){
        byte[] f=ByteBuffer.allocate(payload.length+8).order(LITTLE_ENDIAN)
            .put((byte)0xa5).put((byte)cmd).put((byte)~cmd).put((byte)flag)
            .put((byte)seq).putShort((short)payload.length).put(payload).array();
        f[f.length-1]=crc(f,f.length-1);
        return f;
    }

    // A 512-byte data reply plus its envelope spans multiple Android notifications.
    static final class Reply {
        final byte[] buffer=new byte[4104];
        private int used;
        private static boolean sequenceGreeting(byte[] b,int total,int used){
            return total==28&&used>=total&&b[0]==(byte)0xa5&&b[1]==(byte)0xff&&b[2]==0&&
                b[3]==1&&b[4]==0&&crc(b,total-1)==b[total-1];
        }
        byte[] add(byte[] part,int cmd,int seq)throws IOException{
            if(part.length==0||part.length>buffer.length-used)throw invalid();
            System.arraycopy(part,0,buffer,used,part.length);
            used+=part.length;
            if(used<7)return null;
            int total=8+(buffer[5]&255)+((buffer[6]&255)<<8);
            if(cmd==0x10&&sequenceGreeting(buffer,total,used))
                throw new IOException("This ring uses an encrypted session. Install a BodyReadout build with the Viatom SDK.");
            if(buffer[0]!=(byte)0xa5||buffer[1]!=(byte)cmd||buffer[2]!=(byte)~cmd||
                buffer[3]!=1||buffer[4]!=(byte)seq||total>buffer.length||used>total)throw invalid();
            if(used<total)return null;
            if(buffer[used-1]!=crc(buffer,used-1))throw invalid();
            return Arrays.copyOfRange(buffer,7,used-1);
        }
    }
    static IOException invalid(){return new IOException("Unexpected O2Ring S data. Wake the ring and try again.");}

    interface Link {
        void send(byte[] bytes)throws Exception;
        byte[] receive()throws Exception;
    }
    private final Link link;
    private int sequence;
    O2Ring(Link link){this.link=link;}

    private byte[] request(int cmd,byte... payload)throws Exception{
        int seq=sequence++ & 255;
        link.send(frame(cmd,seq,0,payload));
        Reply response=new Reply();
        byte[] value;
        do{value=response.add(link.receive(),cmd,seq);}while(value==null);
        return value;
    }

    @Override public void start()throws Exception{
        start(java.time.Instant.now().getEpochSecond(),LocalDateTime.now());
    }
    @Override public void close(){} // OximeterLink owns the GATT connection.

    void start(long epochSeconds,LocalDateTime local)throws Exception{
        // The documented one-way T8520 session greeting. No serial is needed or retained.
        byte[] vendor=MessageDigest.getInstance("MD5").digest("lepucloud".getBytes(US_ASCII));
        byte[] greeting=new byte[16];
        for(int i=0;i<8;i++)greeting[i]=vendor[i*2];
        Arrays.fill(greeting,8,12,(byte)'0');
        for(int i=0;i<4;i++)greeting[12+i]=(byte)(epochSeconds>>i);
        for(int i=0;i<16;i++)greeting[i]^=vendor[i];
        link.send(frame(0xff,0,0,greeting));
        if(request(0x10,(byte)0).length!=0)throw invalid();
        // The ring stores wall time verbatim, as expected by the existing .bin reader.
        byte[] clock=ByteBuffer.allocate(8).order(LITTLE_ENDIAN).putShort((short)local.getYear())
            .put((byte)local.getMonthValue()).put((byte)local.getDayOfMonth()).put((byte)local.getHour())
            .put((byte)local.getMinute()).put((byte)local.getSecond()).put((byte)0).array();
        request(0xc0,clock);
        if(request(0x00).length!=40)throw invalid();
    }

    @Override public RingSync.Sample sample()throws Exception{
        byte[] b=request(4);
        if(b.length<26)throw invalid();
        int oxygen=b[6]&255,pulse=b[8]&255,battery=b[13]&255;
        var reading=new PulseOximeter.Reading(b[5]==1&&oxygen>=50&&oxygen<=100?oxygen:0,
            b[5]==1&&pulse>=25&&pulse<=220?pulse:0,battery<=100?battery:-1);
        return new RingSync.Sample(reading,RingSync.state(b[5]&255,0));
    }

    @Override public List<String> recordings()throws Exception{
        request(0xf4); // Clear a stale read handle before asking for the list.
        byte[] b=request(0xf1);
        if(b.length<1||b.length!=1+16*(b[0]&255))throw invalid();
        var names=new TreeSet<String>(Comparator.reverseOrder());
        for(int i=1;i<b.length;i+=16){
            String stamp=new String(b,i,14,US_ASCII);
            if(!stamp.matches("[0-9]{14}"))throw invalid();
            try{LocalDateTime.parse(stamp,CLOCK);}
            catch(java.time.DateTimeException e){throw invalid();}
            names.add(stamp);
        }
        return new ArrayList<>(names);
    }

    @Override public byte[] download(String stamp,IntConsumer percent)throws Exception{
        if(!stamp.matches("[0-9]{14}"))throw invalid();
        byte[] header=request(0xf2,Arrays.copyOf(stamp.getBytes(US_ASCII),20));
        if(header.length<4)throw invalid();
        int size=ByteBuffer.wrap(header).order(LITTLE_ENDIAN).getInt();
        if(size<0||size>1024*1024)throw invalid();
        byte[] bytes=new byte[size];
        int offset=0,last=-1;
        while(offset<size){
            byte[] chunk=request(0xf3,ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putInt(offset).array());
            if(chunk.length==0||chunk.length>512||chunk.length>size-offset)throw invalid();
            System.arraycopy(chunk,0,bytes,offset,chunk.length);
            offset+=chunk.length;
            int p=offset*100/size;
            if(p!=last){percent.accept(p);last=p;}
        }
        request(0xf4);
        return bytes;
    }

    static boolean finished(byte[] data){
        int end=data.length-48;
        return end>=13&&data[0]==1&&data[1]==3&&(end-10)%3==0&&
            data[end+4]==0x48&&data[end+5]==0x12&&data[end+6]==0x5a&&data[end+7]==(byte)0xda&&
            ((data[end+12]&255)|((data[end+13]&255)<<8))==(((end-10)/3)&65535);
    }
}
