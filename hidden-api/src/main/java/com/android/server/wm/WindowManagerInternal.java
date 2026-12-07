package com.android.server.wm;

public interface WindowManagerInternal {
    interface DisplaySecureContentListener {
        void onDisplayHasSecureWindowOnScreenChanged(int displayId, boolean hasSecureWindowOnScreen);
    }

    void registerDisplaySecureContentListener(DisplaySecureContentListener listener);
    void unregisterDisplaySecureContentListener(DisplaySecureContentListener listener);
}
