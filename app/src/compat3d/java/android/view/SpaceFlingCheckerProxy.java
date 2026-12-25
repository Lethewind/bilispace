package android.view;

/**
 * Compatibility stub for non-PICO Android runtimes (e.g. Android emulators or standard Android
 * tablets) where the framework bootclasspath does not provide PICO OS's SpaceFlingCheckerProxy.
 *
 * On PICO OS headsets, Android's parent-first ClassLoader delegation always resolves the real
 * framework class from bootclasspath before looking in the app DEX, so this stub is never loaded
 * on PICO OS devices.
 */
public final class SpaceFlingCheckerProxy {
    public static void onFling() {}

    public static void setFlingFlag(int flag) {}

    public static void requestFlingStatusReport(View view) {}
}
