package com.ys.freeform.server;

import static com.ys.freeform.server.util.Debug.dlog;

import android.view.InputEvent;
import android.view.Surface;

import com.android.server.display.LMOFreeformDisplayAdapter;
import com.ys.freeform.ILMOFreeformDisplayCallback;

public class LMOFreeformService {
    private static final String TAG = "LMOFreeform/LMOFreeformService";

    private LMOFreeformDisplayAdapter displayManager = null;

    public LMOFreeformService(LMOFreeformDisplayAdapter displayManager) {
        this.displayManager = displayManager;
    }

    public void createFreeform(String name, ILMOFreeformDisplayCallback callback,
                               int width, int height, int densityDpi, boolean secure,
                               boolean ownContentOnly, boolean shouldShowSystemDecorations, Surface surface,
                               float refreshRate, long presentationDeadlineNanos) {
        displayManager.createFreeformLocked(name, callback,
                width, height, densityDpi, secure,
                ownContentOnly, shouldShowSystemDecorations, surface,
                refreshRate, presentationDeadlineNanos);
        dlog(TAG, "createFreeform");
    }

    public void injectInputEvent(InputEvent event, int displayId) {
        try {
            InputEvent.class.getMethod("setDisplayId", int.class).invoke(event, displayId);
            SystemServiceHolder.inputManagerService.injectInputEvent(event, 0);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public boolean isRunning() {
        return null != SystemServiceHolder.inputManagerService;
    }
}
