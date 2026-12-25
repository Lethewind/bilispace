package android.view;

import org.robolectric.annotation.internal.DoNotInstrument;

/** PicoTheme initializes ToolbarDefaults even for flat content. No spatial layers on the JVM. */
@DoNotInstrument
public interface ISpaceWindowAttributes {
    static int getLayerDepth0() { return 0; }
    static int getLayerDepthBase() { return 1; }
    static int getLayerDepthBaseX2() { return 2; }
    static int getLayerDepthBaseX4() { return 4; }
}
