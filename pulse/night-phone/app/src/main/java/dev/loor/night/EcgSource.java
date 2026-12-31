package dev.loor.night;

/** One single-channel ECG source. Emit complete, ordered microvolt frames on the recording worker. */
interface EcgSource {
    interface Listener {
        /** Connecting or interrupted. The next frame begins a new continuous strip. */
        void status(String message);
        /** Return true when the selected strap has confirmed skin contact. */
        boolean contact(H10Wear.Contact contact);
        void frame(EcgRecording.Frame frame);
        void intervals(int[] ticks);
        void failed(String reason);
    }
    String model();
    int sampleRate();
    void connect();
    void close();
}
