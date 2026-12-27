package dev.loor.night;

import java.io.IOException;
import java.util.*;

public class SyncDestinationChecks {
    public static void main(String[] args){
        var receipts=new ArrayList<Integer>();
        var queue=new SyncDestination.Outbox(){
            public byte[] read(int i){return new byte[]{(byte)i};}
            public void acknowledge(int i){receipts.add(i);}
        };
        SyncDestination offline=batch->{throw new IOException();};
        offline.deliver(3,queue);
        assert receipts.isEmpty();
        SyncDestination partial=batch->batch.run(record->record[0]!=1);
        partial.deliver(3,queue);
        assert receipts.equals(List.of(0,2));
        receipts.clear();
        SyncDestination lost=batch->batch.run(record->{
            if(record[0]==1)throw new IOException();
            return true;
        });
        lost.deliver(3,queue);
        assert receipts.equals(List.of(0));
        receipts.clear();
        SyncDestination restored=batch->batch.run(record->true);
        restored.deliver(3,queue);
        assert receipts.equals(List.of(0,1,2));
    }
}
