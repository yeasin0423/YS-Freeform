package com.android.server.display;

class DisplayDeviceRepository implements DisplayAdapter.Listener {
    @Override
    public void onDisplayDeviceEvent(DisplayDevice device, int event) {
        throw new RuntimeException("Stub!");
    }

    @Override
    public void onTraversalRequested() {
        throw new RuntimeException("Stub!");
    }
}
