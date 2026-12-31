package dev.loor.pulse;

/** Only a confirmed move from a computer can redirect the watch's pending files. */
enum PhoneHandoff {
    CONNECT, MOVE_SAVED, WAIT;

    static PhoneHandoff choose(boolean paired, boolean phone, boolean samePhone, boolean drained){
        if(drained || samePhone)return CONNECT;
        if(paired && !phone)return MOVE_SAVED;
        return WAIT;
    }
}
