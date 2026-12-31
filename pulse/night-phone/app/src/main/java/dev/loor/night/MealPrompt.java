package dev.loor.night;

import android.app.*;
import android.content.*;
import android.widget.RemoteViews;
import java.text.DateFormat;
import java.util.Date;

/** One private notification for the most recent unanswered test. Older items stay in the inbox. */
public final class MealPrompt extends BroadcastReceiver {
    private static final int ID=73;
    private static final int[] buttons={R.id.meal_fasting,R.id.meal_before,R.id.meal_after,R.id.meal_bedtime,R.id.meal_unsure};
    static String time(long at){
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(at));
    }
    static void refresh(Context c){
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        var items=MeterStore.get(c).rows(true,1);
        if(items.isEmpty()){nm.cancel(ID);return;}
        if(!nm.areNotificationsEnabled())return;
        nm.createNotificationChannel(new NotificationChannel("guide_meal","Blood sugar timing",NotificationManager.IMPORTANCE_DEFAULT));
        var item=items.get(0);
        var content=new RemoteViews(c.getPackageName(),R.layout.meal_prompt);
        content.setTextViewText(R.id.test_time,"Test · "+time(item.at()));
        for(int k=0;k<buttons.length;k++){
            var choice=Glucose.Timing.values()[k];
            var answer=new Intent(c,MealPrompt.class).setIdentifier(item.id()+"-"+choice.name())
                .putExtra("test",item.id()).putExtra("choice",k);
            content.setTextViewText(buttons[k],choice.label);
            content.setOnClickPendingIntent(buttons[k],PendingIntent.getBroadcast(c,k,answer,PendingIntent.FLAG_IMMUTABLE));
        }
        var open=PendingIntent.getActivity(c,ID,new Intent(c,MeterActivity.class).putExtra("inbox",true),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n=new Notification.Builder(c,"guide_meal").setSmallIcon(R.drawable.ic_glucose)
            .setVisibility(Notification.VISIBILITY_SECRET).setContentTitle("Blood sugar · Before or after food?")
            .setContentText(time(item.at())+" · Tap to choose").setContentIntent(open)
            .setStyle(new Notification.DecoratedCustomViewStyle()).setCustomBigContentView(content).build();
        nm.notify(ID,n);
    }
    @Override public void onReceive(Context c,Intent i){
        long id=i.getLongExtra("test",-1);
        int k=i.getIntExtra("choice",-1);
        if(id<=0||k<0||k>=buttons.length)return;
        PendingResult result=goAsync();
        MeterStore.worker.execute(()->{
            try{answer(c,id,Glucose.Timing.values()[k]);}finally{result.finish();}
        });
    }
    static void answer(Context c,long id,Glucose.Timing timing){
        if(MeterStore.get(c).answer(id,timing))PressureSync.retry(c);
        refresh(c);
    }
}
