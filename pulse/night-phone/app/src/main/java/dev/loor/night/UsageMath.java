package dev.loor.night;

import java.util.*;

/** Turns Android's app events into the time each app was in front. No Android classes, so it can be checked on a computer. */
final class UsageMath {
    // Same numbers as android.app.usage.UsageEvents.Event.
    static final int RESUMED=1,PAUSED=2,SCREEN_OFF=16,UNLOCKED=18,STOPPED=23,SHUTDOWN=26,STARTUP=27;
    record Event(int type,String app,String screen,long at){}
    record Use(String app,long from,long to){}

    /** Events in time order. "now" closes an app that is still open, or -1 if the screen is off. */
    static List<Use> uses(List<Event> events,Set<String> skip,long now){
        var out=new ArrayList<Use>();
        var open=new LinkedHashMap<String,String>();
        String top=null;long since=0,last=0;
        for(Event e:events){
            long at=Math.max(last,e.at());
            // After a crash or an empty battery the end is unknown. Stop at the last thing seen.
            long end=e.type()==STARTUP?last:at;
            String key=e.app()+"/"+e.screen();
            switch(e.type()){
                case RESUMED:
                    if(skip.contains(e.app()))open.clear();
                    open.remove(key);open.put(key,e.app());break;
                case PAUSED: case STOPPED: open.remove(key);break;
                case SCREEN_OFF: case SHUTDOWN: case STARTUP: open.clear();break;
                default: last=at;continue;
            }
            last=at;
            String front=null;
            for(String app:open.values())front=app;
            if(front!=null&&skip.contains(front))front=null;
            if(Objects.equals(front,top))continue;
            add(out,top,since,end);
            top=front;since=at;
        }
        if(now>=0)add(out,top,since,now);
        return out;
    }
    private static void add(List<Use> out,String app,long from,long to){
        if(app==null||to<=from)return;
        if(!out.isEmpty()){
            Use before=out.get(out.size()-1);
            // Moving between two screens of one app leaves a tiny gap.
            if(before.app().equals(app)&&from-before.to()<=1500){out.set(out.size()-1,new Use(app,before.from(),to));return;}
        }
        out.add(new Use(app,from,to));
    }
    static List<Use> clip(List<Use> all,long from,long to){
        var out=new ArrayList<Use>();
        for(Use u:all)if(u.to()>from&&u.from()<to&&Math.min(to,u.to())-Math.max(from,u.from())>=1000)
            out.add(new Use(u.app(),Math.max(from,u.from()),Math.min(to,u.to())));
        return out;
    }
    static int unlocks(List<Event> events,long from,long to){
        int n=0;for(Event e:events)if(e.type()==UNLOCKED&&e.at()>=from&&e.at()<to)n++;
        return n;
    }
    /** App to time, longest first. */
    static LinkedHashMap<String,Long> totals(List<Use> uses){
        var sum=new HashMap<String,Long>();
        for(Use u:uses)sum.merge(u.app(),u.to()-u.from(),Long::sum);
        var out=new LinkedHashMap<String,Long>();
        sum.entrySet().stream().sorted((a,b)->Long.compare(b.getValue(),a.getValue())).forEach(e->out.put(e.getKey(),e.getValue()));
        return out;
    }
}
