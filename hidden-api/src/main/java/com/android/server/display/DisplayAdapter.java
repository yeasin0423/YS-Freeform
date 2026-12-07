package com.android.server.display;

import android.content.Context;
import android.os.Handler;
import com.android.server.display.feature.DisplayManagerFlags;
import java.io.PrintWriter;

abstract class DisplayAdapter {
    public static final int DISPLAY_DEVICE_EVENT_ADDED = 1;
    public static final int DISPLAY_DEVICE_EVENT_CHANGED = 2;
    public static final int DISPLAY_DEVICE_EVENT_REMOVED = 3;

    public DisplayAdapter(DisplayManagerService.SyncRoot syncRoot, Context context,
            Handler handler, Listener listener, String name,
            DisplayManagerFlags featureFlags) {
        throw new RuntimeException("Stub!");
    }

    public void dumpLocked(PrintWriter pw) { throw new RuntimeException("Stub!"); }
    public final Context getContext() { throw new RuntimeException("Stub!"); }
    public final Handler getHandler() { throw new RuntimeException("Stub!"); }
    public final String getName() { throw new RuntimeException("Stub!"); }
    public final DisplayManagerService.SyncRoot getSyncRoot() { throw new RuntimeException("Stub!"); }
    public void registerLocked() { throw new RuntimeException("Stub!"); }
    public static android.view.Display.Mode createMode(int width, int height, float refreshRate) {
        throw new RuntimeException("Stub!");
    }
    protected final void sendDisplayDeviceEventLocked(DisplayDevice device, int event) {
        throw new RuntimeException("Stub!");
    }
    protected final void sendTraversalRequestLocked() { throw new RuntimeException("Stub!"); }

    public interface Listener {
        void onDisplayDeviceEvent(DisplayDevice device, int event);
        void onTraversalRequested();
    }
}
