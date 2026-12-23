package com.ys.freeform.server.ui;

import android.os.Build;
import android.view.WindowManager;
import android.view.WindowManagerHidden;

import dev.rikka.tools.refine.Refine;

/** Window-frame options that keep this module's coordinate math exact on every display shape. */
public final class WindowFrameCompat {
    private WindowFrameCompat() {}

    /**
     * Prevents WindowManagerService from playing its own move animation when this window is moved
     * or resized. The minimize, iconify and restore transitions move the real window to its final
     * bounds in one step while it is hidden behind the snapshot copy. Without this flag the move
     * animation can still be running when the live window is revealed, which displaces it from the
     * copy for a moment and reads as a jump.
     */
    public static void disableMoveAnimation(WindowManager.LayoutParams params) {
        WindowManagerHidden.LayoutParams hidden = Refine.unsafeCast(params);
        hidden.privateFlags |= WindowManagerHidden.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION;
    }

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
