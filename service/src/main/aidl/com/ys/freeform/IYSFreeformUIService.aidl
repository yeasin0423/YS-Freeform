package com.ys.freeform;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.view.InputEvent;
import android.view.Surface;
import android.os.IBinder;
import com.ys.freeform.IYSFreeformDisplayCallback;

/** {@hide} */
interface IYSFreeformUIService {
    // start freeform in system
    void startAppInFreeform(String packageName, String activityName, int userId, int taskId,
                       in PendingIntent pendingIntent, int width, int height, int densityDpi) = 0;
    // remove freeform by freeformId: packageName,activityName,userId
    void removeFreeform(String freeformId) = 1;
    // create freeform in user
    void createFreeformInUser(String name, int width, int height, int densityDpi, float refreshRate,
                       long presentationDeadlineNanos, boolean secure, boolean ownContentOnly,
                       boolean shouldShowSystemDecorations, in Surface surface,
                       IYSFreeformDisplayCallback callback) = 2;
    void resizeFreeform(IBinder appToken, int width, int height, int densityDpi) = 3;
    void releaseFreeform(IBinder appToken) = 4;
    boolean ping() = 5;
    // Let the sidebar's overlay windows stay visible over Settings and other system screens.
    void prepareSystemOverlay() = 6;
    // Publish the extra edge-swipe band beside the sidebar handle. side: -1 left, 1 right,
    // 0 disabled; the rectangle is in display coordinates.
    void setSidebarGestureRegion(int side, int left, int top, int right, int bottom) = 7;
}
