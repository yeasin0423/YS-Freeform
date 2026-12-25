package com.android.server.wm;

/**
 * Compile-time declaration only. The real class is provided by the framework at runtime.
 * Vendor-specific members are accessed reflectively so this works on AOSP/GSI too.
 */
public abstract class WindowManagerInternal {
    /** Visible height of the IME window above the system-bar/dock area for a display. */
    public abstract int getInputMethodWindowVisibleHeight(int displayId);
}
