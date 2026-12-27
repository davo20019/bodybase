package dev.loor.pulse;

/** Use elapsed time throughout. A stale or invalid sample clears the Mac's last pulse. */
final class Signal {
    static final long LIFETIME = 3 * 60 * 60 * 1000L;
    private int bpm;
    private long at = -1;

    boolean record(float value, int quality, long time) {
        if (time < at) return false;
        at = time;
        bpm = quality > 0 && Float.isFinite(value) && value > 0 && value <= 65535
            ? Math.round(value) : 0;
        return bpm>0;
    }

    int current(long now) {
        return now >= at && now - at < 5000 ? bpm : 0;
    }

    // Bluetooth Heart Rate Measurement 0x2A37. No inferred contact or RR intervals.
    byte[] packet(long now) {
        int v = current(now);
        return v > 255 ? new byte[]{1, (byte)v, (byte)(v >> 8)} : new byte[]{0, (byte)v};
    }
}
