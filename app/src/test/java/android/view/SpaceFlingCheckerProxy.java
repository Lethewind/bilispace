package android.view;

import org.robolectric.annotation.internal.DoNotInstrument;

/** PICO Compose reports the end of a fling to the headset OS, absent on Robolectric. */
@DoNotInstrument
public final class SpaceFlingCheckerProxy {
    private SpaceFlingCheckerProxy() {}

    public static int reports;
    public static void onFling() {}
    public static void setFlingFlag(int flag) {}
    public static void requestFlingStatusReport(View root) { reports++; }
}
