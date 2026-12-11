package com.ys.freeform.server.ui;

import static com.ys.freeform.server.util.Debug.dlog;

import android.app.PendingIntent;
import android.content.Context;
import android.os.Handler;

import java.util.HashMap;

public class FreeformWindowManager {
    private static final HashMap<String, FreeformWindow> freeformWindows = new HashMap<>(1);
    private static final String TAG = "FreeformWindowManager";

    // Both the UI service thread and each window's own thread add/remove windows, so every
    // access to the shared map has to be serialized or HashMap can corrupt itself.
    public static synchronized void addWindow(
            Handler handler, Context context,
            String packageName, String activityName, int userId, int taskId,
            PendingIntent pendingIntent, int width, int height, int densityDpi) {
        AppConfig appConfig = new AppConfig(packageName, activityName, pendingIntent, userId, taskId);
        FreeformConfig freeformConfig = new FreeformConfig(width, height, densityDpi);
        FreeformWindow window = new FreeformWindow(handler, context, appConfig, freeformConfig);
        dlog(TAG, "addWindow: " + packageName + "/" + activityName + ", freeformId=" + window.getFreeformId()
                + ", existing freeformWindows=" + freeformWindows);

        // if freeform exist, remove old
        freeformWindows.forEach((ignored, oldWindow) -> {
            oldWindow.close();
        });
        freeformWindows.clear();

        freeformWindows.put(window.getFreeformId(), window);
    }

    /**
     * Whether a freeform window (or a window that is being torn down) is currently registered.
     * The three-finger gesture uses this to avoid floating the overlay's own launcher task.
     */
    public static synchronized boolean hasWindow() {
        return !freeformWindows.isEmpty();
    }

    /**
     * @param freeformId packageName,activityName,userId
     */
    public static synchronized void removeWindow(String freeformId, Boolean close) {
        FreeformWindow removedWindow = freeformWindows.remove(freeformId);
        if (close && removedWindow != null)
            removedWindow.close();
    }

    /**
     * Removes {@code window} only if it is still the window registered for its id. A replacement
     * window can already be installed under the same id while the old window is still tearing down.
     */
    public static synchronized void removeWindow(FreeformWindow window) {
        String freeformId = window.getFreeformId();
        if (freeformWindows.get(freeformId) == window) {
            freeformWindows.remove(freeformId);
        }
    }

    public static synchronized void removeWindow(String freeformId) {
        removeWindow(freeformId, false /*close*/);
    }
}
