package com.ys.freeform.server;

import static com.ys.freeform.server.util.Debug.dlog;

import android.util.Log;
import android.view.InputEvent;
import android.view.Surface;

import com.android.server.display.YSFreeformDisplayAdapter;
import com.ys.freeform.IYSFreeformDisplayCallback;

import java.lang.reflect.Method;

public class YSFreeformService {
    private static final String TAG = "YS-Freeform/YSFreeformService";
    /** Resolved once: input injection runs for every forwarded touch event. */
    private static final Method SET_DISPLAY_ID = resolveSetDisplayId();

    private YSFreeformDisplayAdapter displayManager = null;

    public YSFreeformService(YSFreeformDisplayAdapter displayManager) {
        this.displayManager = displayManager;
    }

    public void createFreeform(String name, IYSFreeformDisplayCallback callback,
                               int width, int height, int densityDpi, boolean secure,
                               boolean ownContentOnly, boolean shouldShowSystemDecorations, Surface surface,
                               float refreshRate, long presentationDeadlineNanos) {
        displayManager.createFreeformLocked(name, callback,
                width, height, densityDpi, secure,
                ownContentOnly, shouldShowSystemDecorations, surface,
                refreshRate, presentationDeadlineNanos);
        dlog(TAG, "createFreeform");
    }

    private static Method resolveSetDisplayId() {
        try {
            return InputEvent.class.getMethod("setDisplayId", int.class);
        } catch (Throwable error) {
            Log.e(TAG, "InputEvent.setDisplayId is unavailable", error);
            return null;
        }
    }

    public void injectInputEvent(InputEvent event, int displayId) {
        // This runs on a system_server handler: never let a failed injection take down the
        // process. Each touch event would otherwise be able to kill the whole framework.
        try {
            Method setDisplayId = SET_DISPLAY_ID;
            if (setDisplayId == null) return;
            setDisplayId.invoke(event, displayId);
            if (!SystemServiceHolder.inputManagerService.injectInputEvent(event, 0)) {
                Log.w(TAG, "injectInputEvent returned false: displayId=" + displayId
                        + " event=" + event);
            }
        } catch (Exception e) {
            Log.e(TAG, "injectInputEvent failed: displayId=" + displayId + " event=" + event, e);
        }
    }

    public boolean isRunning() {
        return null != SystemServiceHolder.inputManagerService;
    }
}
