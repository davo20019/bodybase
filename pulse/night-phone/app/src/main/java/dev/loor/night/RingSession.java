package dev.loor.night;

import java.util.List;
import java.util.function.IntConsumer;

/** A single selected oximeter. Session-specific transport stays out of history and reporting. */
interface RingSession extends AutoCloseable {
    void start() throws Exception;
    RingSync.Sample sample() throws Exception;
    default PulseOximeter.Reading live() throws Exception {return sample().reading();}
    List<String> recordings() throws Exception;
    byte[] download(String stamp,IntConsumer progress) throws Exception;
    @Override void close();
}
