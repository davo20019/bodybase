package dev.loor.night;

/** In memory only, inside a user-started foreground session. All events use elapsed time. */
final class WatchSleep {
    enum Action { START, STOP, CONTINUE, IGNORE }
    static final long TIMEOUT=6*60000L;
    private String active,previous;
    private volatile long deadline;

    Action event(String verb,String id,long now){
        if(id==null||id.isEmpty())return Action.IGNORE;
        if(active==null){
            if("stop".equals(verb))previous=id;
            if(!"start".equals(verb)||id.equals(previous))return Action.IGNORE;
            active=id;
            deadline=now+TIMEOUT;
            return Action.START;
        }
        if(!active.equals(id))return Action.IGNORE;
        if("stop".equals(verb)||expired(now)){
            finish();
            return Action.STOP;
        }
        if(!"renew".equals(verb)&&!"start".equals(verb))return Action.IGNORE;
        deadline=now+TIMEOUT;
        return Action.CONTINUE;
    }
    boolean expired(long now){return now>=deadline;}
    void finish(){
        if(active!=null)previous=active;
        active=null;
        deadline=0;
    }
}
