package dev.loor.night;

/** Bluetooth Heart Rate Measurement contact flags. All times use elapsedRealtime. */
final class H10Wear {
    static final long FRESH=5000, REMOVED=10000, SIGNAL_LOST=30000;
    private long positive=-1, removed=-1, lastFrame=-1;
    private boolean confirmed;

    enum Contact { ON, OFF, UNKNOWN }
    static Contact contact(byte[] packet){
        if(packet==null||packet.length<2||((packet[0]&1)!=0&&packet.length<3)||(packet[0]&4)==0)
            return Contact.UNKNOWN;
        return (packet[0]&2)!=0?Contact.ON:Contact.OFF;
    }

    void update(Contact contact,long now){
        if(contact==Contact.ON){
            confirmed=positive>=0&&now>positive&&now-positive<=FRESH;
            positive=now;
            removed=-1;
        }else{
            disconnected();
            if(contact==Contact.OFF&&removed<0)removed=now;
        }
    }
    void disconnected(){positive=-1;confirmed=false;}
    boolean worn(long now){return confirmed&&now-positive<=FRESH;}
    void savedFrame(long now){lastFrame=now;}
    boolean shouldSave(long now){
        return lastFrame>=0&&((removed>=0&&now-removed>=REMOVED)||now-lastFrame>=SIGNAL_LOST);
    }
}
