package dev.loor.pulse;

// Retain the manifest entry for upgrades. No direct SDK sensors in this build.
public final class DirectActivity extends android.app.Activity {
    static final boolean busy=false;
    @Override public void onCreate(android.os.Bundle state){super.onCreate(state);finish();}
}
