package com.android.server.display;

class DisplayDeviceRepository {
    public interface Listener {
        void onDisplayDeviceEventLocked(DisplayDevice device, int event);
        void onTraversalRequested();
    }
}
