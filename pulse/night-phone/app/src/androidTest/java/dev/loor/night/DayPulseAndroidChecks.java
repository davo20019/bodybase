package dev.loor.night;

import dev.loor.brand.PulseStore;
import dev.loor.brand.PulseWindow;
import dev.loor.brand.PulseWindow.Point;
import java.util.List;

/** Exercise a disposable guestcheck database only. */
final class DayPulseAndroidChecks {
    static void run(android.content.Context c){
        if(!c.getPackageName().equals("dev.loor.night.guestcheck"))throw new AssertionError();
        long now=System.currentTimeMillis(),start=PulseWindow.start(now);
        var store=PulseStore.get(c);
        var points=List.of(new Point(start,66),new Point(start+180000,74));
        store.save(points,now);
        store.save(PulseWindow.decode(PulseWindow.encode(points),now),now);
        if(!store.read(now).equals(points))throw new AssertionError("Resend changed samples");
        if(store.read(now+60000).size()!=1||!store.read(now+PulseWindow.DAY).isEmpty())
            throw new AssertionError("Window expiry");
    }
}
