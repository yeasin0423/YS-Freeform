package com.ys.freeform.server.ui;

import android.os.Build;
import android.view.WindowManager;

/** Window-frame options that keep this module's coordinate math exact on every display shape. */
public final class WindowFrameCompat {
    private WindowFrameCompat() {}

    /**
     * Anchors the window's containing frame to the full display instead of the inset app area.
     *
     * The floating window is positioned by its center ({@code display / 2 + (x, y)}) and the
     * full-screen overlays by their top-left corner ({@code 0, 0}). By default the window manager
     * lays Gravity.CENTER out against the display frame with the system-bar insets removed and
     * clamped to the display cutout, and that frame can also be reduced by the IME. That made the
     * real window sit a few tens of pixels away from the rect computed for it, so the snapshot
     * copy landed off target and the window jumped when the copy was revealed. Pin the containing
     * frame to the whole display; the floating window still clamps itself clear of the bars and
     * cutout.
     */
    public static void useFullDisplayFrame(WindowManager.LayoutParams params) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.setFitInsetsTypes(0);
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
    }
}
