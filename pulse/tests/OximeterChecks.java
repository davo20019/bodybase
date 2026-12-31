package dev.loor.night;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.LocalDateTime;
import java.util.*;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;

/** Generated recordings, no addresses, identifiers, captures or personal data. */
public final class OximeterChecks {
    static void check(boolean condition){if(!condition)throw new AssertionError();}
    static byte[] hex(String s){return HexFormat.of().parseHex(s);}
    static void reject(byte[] frame)throws Exception{
        try{new O2Ring.Reply().add(frame,4,3);throw new AssertionError();}
        catch(IOException expected){}
    }
    static class Peripheral implements O2Ring.Link {
        final ArrayDeque<byte[]> pending=new ArrayDeque<>();
        final String name="20250101000000";
        final List<Integer> commands=new ArrayList<>();
        byte[] data=new byte[10+3*51000+48];
        int offset,seq;
        boolean empty;
        Peripheral(){
            data[0]=1;data[1]=3;
            System.arraycopy(hex("48125ada"),0,data,data.length-44,4);
            ByteBuffer.wrap(data).order(LITTLE_ENDIAN).putShort(data.length-36,(short)51000);
            for(int i=10;i<data.length-48;i+=3){
                data[i]=(byte)(95+i%4);
                data[i+1]=(byte)(70+i%9);
            }
        }
        public void send(byte[] b){
            check(pending.isEmpty());
            int cmd=b[1]&255;
            commands.add(cmd);
            check(b[0]==(byte)0xa5&&b[2]==(byte)~cmd&&b[3]==0);
            if(cmd==255){check(b.length==24&&b[4]==0);return;}
            check(b[4]==(byte)seq++);
            byte[] value=switch(cmd){
                case 0x10->{check(b.length==9&&b[7]==0);yield new byte[0];}
                case 0xc0->{
                    check(Arrays.equals(Arrays.copyOfRange(b,7,15),hex("e907010203040500")));
                    yield new byte[0];
                }
                case 0->new byte[40];
                case 4->{
                    byte[] live=new byte[26];live[5]=1;live[6]=96;live[8]=(byte)255;live[13]=62;
                    yield live;
                }
                case 0xf4->new byte[0];
                case 0xf1->ByteBuffer.allocate(17).put((byte)1).put(name.getBytes(US_ASCII)).array();
                case 0xf2->{
                    check(Arrays.equals(Arrays.copyOfRange(b,7,27),Arrays.copyOf(name.getBytes(US_ASCII),20)));
                    offset=0;
                    yield ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putInt(data.length).array();
                }
                case 0xf3->{
                    check(offset==ByteBuffer.wrap(b).order(LITTLE_ENDIAN).getInt(7));
                    int start=offset;
                    offset=Math.min(data.length,offset+512);
                    yield empty?new byte[0]:Arrays.copyOfRange(data,start,offset);
                }
                default->throw new AssertionError();
            };
            byte[] reply=O2Ring.frame(cmd,b[4],1,value);
            for(int pos=0;pos<reply.length;pos+=244)
                pending.add(Arrays.copyOfRange(reply,pos,Math.min(reply.length,pos+244)));
        }
        public byte[] receive(){return pending.remove();}
    }
    public static void main(String[] args)throws Exception{
        check(PulseOximeter.identify(null,true,false,false)==PulseOximeter.STANDARD);
        check(PulseOximeter.identify("T8520_test",false,false,false)==PulseOximeter.WELLUE);
        check(PulseOximeter.identify("S8-AW",false,false,false)==PulseOximeter.WELLUE);
        check(PulseOximeter.identify("O2Ring",false,false,false)==null);
        check(PulseOximeter.identify(null,false,false,false)==null);
        check(Arrays.equals(O2Ring.frame(0xe1,2,0,new byte[0]),hex("a5e11e00020000bf")));
        byte[] frame=O2Ring.frame(4,3,1,new byte[26]);
        for(int i=0;i<frame.length;i++){
            byte[] corrupt=frame.clone();
            corrupt[i]^=1;
            if(i!=5&&i!=6)reject(corrupt);
        }
        reject(O2Ring.frame(4,2,1,new byte[0]));
        reject(O2Ring.frame(4,3,0,new byte[0]));
        reject(O2Ring.frame(5,3,1,new byte[0]));
        reject(hex("a504fb0103ffff"));
        // Some firmware acknowledges the greeting, sometimes together with a setup response.
        // Never interpret encrypted payloads as measurements in the open protocol reader.
        byte[] greeting=O2Ring.frame(255,0,1,new byte[20]);
        for(int extra:new int[]{0,8}){
            byte[] packet=Arrays.copyOf(greeting,greeting.length+extra);
            if(extra>0)System.arraycopy(O2Ring.frame(16,0,252,new byte[0]),0,packet,greeting.length,extra);
            var parser=new O2Ring.Reply();
            check(parser.add(Arrays.copyOfRange(packet,0,6),16,0)==null);
            try{parser.add(Arrays.copyOfRange(packet,6,packet.length),16,0);throw new AssertionError();}
            catch(IOException expected){check(expected.getMessage().contains("Viatom SDK"));}
        }
        var removal=new RingSync();
        check(RingSync.state(1,2)==RingSync.State.WORN);
        check(RingSync.state(3,2)==RingSync.State.UNKNOWN);
        check(!removal.ready(RingSync.state(0,2),0));
        check(!removal.ready(RingSync.state(0,2),9000));
        check(!removal.ready(RingSync.state(1,2),10000));
        check(!removal.ready(RingSync.state(2,2),17000));
        check(!removal.ready(RingSync.state(3,2),18000));
        check(!removal.ready(RingSync.state(0,0),25000));
        check(!removal.ready(RingSync.state(0,0),49000)); // radio gap
        check(!removal.ready(RingSync.state(0,0),57000));
        check(removal.ready(RingSync.state(2,0),64000));
        check(new RingSync().ready(RingSync.state(0,3),0));
        var device=new Peripheral();
        var ring=new O2Ring(device);
        ring.start(1735787045L,LocalDateTime.of(2025,1,2,3,4,5));
        check(ring.live().equals(new PulseOximeter.Reading(96,0,62)));
        check(ring.recordings().equals(List.of(device.name)));
        check(device.commands.equals(List.of(255,16,192,0,4,244,241)));
        var progress=new ArrayList<Integer>();
        byte[] recording=ring.download(device.name,progress::add);
        check(O2Ring.finished(recording)&&Arrays.equals(recording,device.data));
        check(progress.get(progress.size()-1)==100&&device.commands.get(device.commands.size()-1)==244);
        recording[recording.length-44]=0;
        check(!O2Ring.finished(recording));
        var saved=new ArrayList<String>();
        RingSync.Store store=(stamp,bytes)->{
            check(Arrays.equals(bytes,device.data));
            saved.add(stamp);
        };
        device.data[device.data.length-44]=0;
        check(RingSync.transfer(ring,s->{},store).equals(new RingSync.Result(0,1))&&saved.isEmpty());
        device.data[device.data.length-44]=0x48;
        try{RingSync.transfer(ring,s->{},(stamp,data)->{throw new IOException();});throw new AssertionError();}
        catch(IOException expected){}
        check(RingSync.transfer(ring,s->{},store).equals(new RingSync.Result(1,0))&&saved.equals(List.of(device.name)));
        try{
            Thread.currentThread().interrupt();
            RingSync.transfer(ring,s->{},store);
            throw new AssertionError();
        }catch(InterruptedException expected){check(saved.size()==1);}
        finally{Thread.interrupted();}
        device.empty=true;
        try{ring.download(device.name,p->{});throw new AssertionError();}catch(IOException expected){}
        // Standard PLX with decimal SFLOAT, optional fields, suspect data and reserved values.
        check(PulseOximeter.measurement(hex("00caf34800"),false).equals(new PulseOximeter.Reading(97,72,-1)));
        check(PulseOximeter.measurement(hex("0161004800e9070102030405"),true).oxygen()==97);
        check(PulseOximeter.measurement(hex("0f6100480000000000000000008000000000"),false).pulse()==72);
        for(String bad:List.of("","006100","00ff074800","04610048000080","0861004800080000","0361004800"))
            check(PulseOximeter.measurement(hex(bad),false).oxygen()==0);
        check(PulseOximeter.measurement(hex("02610048000002"),true).oxygen()==0);
        System.out.println("Oximeter checks passed");
    }
}
