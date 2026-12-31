package dev.loor.night;

import android.content.Context;
import java.io.IOException;

/** A successful send means the destination has accepted this exact record.
 * A missing receipt leaves it in the local outbox for the next pass. */
interface SyncDestination {
    interface Session { boolean send(byte[] record) throws IOException; }
    interface Batch { void run(Session session) throws IOException; }
    void connect(Batch batch) throws Exception;

    static SyncDestination active(Context context){
        if(!PhoneHost.LOCAL)return pairedMac(context);
        return batch->batch.run(record->{
            try{
                PhoneHost.call(context,"save",new String(record,java.nio.charset.StandardCharsets.UTF_8));
                return true;
            }catch(RuntimeException rejected){return false;}
        });
    }

    static SyncDestination pairedMac(Context context){
        return batch->Push.connected(context,(socket,out)->batch.run(record->{
            out.write(record);
            out.write(10);
            out.flush();
            return socket.getInputStream().read()==2;
        }));
    }

    interface Outbox {
        byte[] read(int index) throws IOException;
        void acknowledge(int index) throws IOException;
    }

    // A receiver can close on a rejected record. Skip it for this pass only,
    // then reconnect for later records. Stop on connection or storage failure.
    default void deliver(int count,Outbox records){
        int[] next={0};
        while(next[0]<count){
            int before=next[0];
            try{
                connect(session->{
                    while(next[0]<count){
                        int i=next[0];
                        boolean accepted=session.send(records.read(i));
                        next[0]++;
                        if(!accepted)return;
                        records.acknowledge(i);
                    }
                });
            }catch(Exception unavailable){return;}
            if(next[0]==before)return;
        }
    }
}
