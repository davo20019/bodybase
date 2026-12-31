package dev.loor.night;

import android.content.Context;
import dev.loor.brand.PulseWindow;
import dev.loor.brand.PulseStore;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Direct watch data only. Bucket by UTC minute so a late batch cannot shift coverage. */
final class DayPulseReader {
    private static final Executor worker=Executors.newSingleThreadExecutor();
    private final Context app;
    private final Consumer<DayPulse> result;
    DayPulseReader(Context context,Consumer<DayPulse> result){
        app=context.getApplicationContext();
        this.result=result;
    }
    void read(){
        worker.execute(()->{
            long now=System.currentTimeMillis();
            var day=new DayPulse(PulseWindow.start(now)+DayPulse.DAY);
            try{
                for(var p:PulseStore.get(app).read(now))day.add(p.at(),p.bpm());
            }catch(RuntimeException e){
                app.getMainExecutor().execute(()->result.accept(null));
                return;
            }
            day.asOf=now;
            app.getMainExecutor().execute(()->result.accept(day));
        });
    }
}
