package dev.loor.pulse;

/** A single receiver per session. Android may resolve a bonded device's rotating address.
 * Never infer continuity using a display name, timing or just the fact that a device is bonded. */
final class Approval<T> {
    private T approved;
    private T subscriber;
    private long revision;

    boolean subscribe(T device) {
        if (subscriber != null) return device.equals(subscriber);
        subscriber = device;
        revision++;
        return true;
    }
    void disconnect(T device) {
        if (device.equals(subscriber)) {
            subscriber = null;
            revision++;
        }
    }
    boolean sharing() { return subscriber != null && subscriber.equals(approved); }
    boolean waiting() { return subscriber != null && !sharing(); }
    boolean changed() { return waiting() && approved != null; }
    T current() { return subscriber; }
    long request() { return revision; }
    void approve(long request) {
        if (request == revision && waiting()) approved = subscriber;
    }
    T decline(long request){
        if(request!=revision||!waiting())return null;
        T rejected=subscriber;
        disconnect(rejected);
        return rejected;
    }
    void end() { approved = subscriber = null; revision++; }
}
