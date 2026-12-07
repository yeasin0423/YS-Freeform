package com.android.server.display;

import android.content.Context;
import android.os.IBinder;
import android.view.Surface;
import android.view.SurfaceControlHidden;

abstract class DisplayDevice {
    public DisplayDevice(DisplayAdapter displayAdapter, IBinder displayToken,
            String uniqueId, Context context) {
        throw new RuntimeException("Stub!");
    }

    public final IBinder getDisplayTokenLocked() { throw new RuntimeException("Stub!"); }
    public final String getUniqueId() { throw new RuntimeException("Stub!"); }
    public abstract boolean hasStableUniqueId();
    public abstract DisplayDeviceInfo getDisplayDeviceInfoLocked();
    public void configureSurfaceLocked(SurfaceControlHidden.Transaction t) {
        throw new RuntimeException("Stub!");
    }
    public void configureDisplaySizeLocked(SurfaceControlHidden.Transaction t) {
        throw new RuntimeException("Stub!");
    }
    public final void setSurfaceLocked(SurfaceControlHidden.Transaction t, Surface surface) {
        throw new RuntimeException("Stub!");
    }
}
