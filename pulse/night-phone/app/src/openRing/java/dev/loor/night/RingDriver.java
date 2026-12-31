package dev.loor.night;

import android.app.Application;
import android.bluetooth.le.ScanResult;

/** No vendor binaries required for PLX and the original OxyII protocol. */
final class RingDriver {
    static RingSession create(Application app,ScanResult item,boolean live){return null;}
}
