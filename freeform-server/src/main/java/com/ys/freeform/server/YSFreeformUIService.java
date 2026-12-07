package com.ys.freeform.server;

import static android.os.Process.SYSTEM_UID;

import android.app.PendingIntent;
import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.ServiceManager;
import android.util.Log;
import android.view.Surface;

import java.util.Arrays;

import com.android.server.ServiceThread;
import com.android.server.display.YSFreeformDisplayAdapter;

import com.ys.freeform.IYSFreeformDisplayCallback;
import com.ys.freeform.IYSFreeformUIService;
import com.ys.freeform.server.ui.FreeformWindowManager;

public class YSFreeformUIService extends IYSFreeformUIService.Stub {

    private static final String TAG = "YS-Freeform/YSFreeformUIService";
    private static final String SERVICE_NAME = "ys_freeform";
    private static final String CORE_PACKAGE = "com.ys.freeform";
    private static final String SIDEBAR_PACKAGE = "com.ys.sidebar";

    private Context systemContext = null;
    private YSFreeformDisplayAdapter displayManager = null;
    private YSFreeformService ysFreeformService = null;
    // private Handler uiHandler = null;
    // Freeform windows live inside system_server, so hosting them on the main looper means
    // every slow bit of freeform work (layout inflation, icon loading, input injection) freezes
    // the whole system and can even make system_server ANR. Give them their own looper instead.
    private Handler handler = null;
    public YSFreeformUIService(Context context, YSFreeformDisplayAdapter displayManager, YSFreeformService ysFreeformService) {
        if (null == context || null == displayManager || null == ysFreeformService) return;

        this.systemContext = context;
        this.displayManager = displayManager;
        this.ysFreeformService = ysFreeformService;
        // this.uiHandler = displayManager.getUiHandler();
        // this.handler = displayManager.getHandler();
        ServiceThread thread = new ServiceThread(
                "YSFreeformUIService", Process.THREAD_PRIORITY_DISPLAY, true /*allowIo*/);
        thread.start();
        handler = thread.getThreadHandler();

        SystemServiceHolder.init();
        try {
            ServiceManager.addService(SERVICE_NAME, this);
            Log.i(TAG, "add SystemService: " + ServiceManager.getService(SERVICE_NAME));
        } catch (Exception e) {
            Log.e(TAG, "add " + SERVICE_NAME + " service failed: " + e);
        }
    }

    @Override
    public void startAppInFreeform(
            String packageName, String activityName, int userId, int taskId,
            PendingIntent pendingIntent, int width, int height, int densityDpi) {
        enforceFrontendCaller();
        Log.d(TAG, "startAppInYSFreeform: " + packageName + "/" + activityName + ", taskId=" + taskId);
        // The input/window services may not exist yet when the display service is first seen.
        SystemServiceHolder.init();
        FreeformWindowManager.addWindow(
                handler, systemContext,
                packageName, activityName, userId, taskId, pendingIntent,
                width, height, densityDpi);
    }

    @Override
    public void removeFreeform(String freeformId) {
        enforceFrontendCaller();
        FreeformWindowManager.removeWindow(freeformId, true /*close*/);
    }

    @Override
    public void createFreeformInUser(
            String name, int width, int height, int densityDpi, float refreshRate,
            long presentationDeadlineNanos, boolean secure, boolean ownContentOnly,
            boolean shouldShowSystemDecorations, Surface surface,
            IYSFreeformDisplayCallback callback
    ) {
        enforceSystemCaller();
        displayManager.createFreeformLocked(
                name, callback,
                width, height, densityDpi,
                secure, ownContentOnly, shouldShowSystemDecorations,
                surface, refreshRate, presentationDeadlineNanos
        );
    }

    @Override
    public void resizeFreeform(IBinder appToken, int width, int height, int densityDpi) {
        enforceSystemCaller();
        displayManager.resizeFreeform(appToken, width, height, densityDpi);
    }

    @Override
    public void releaseFreeform(IBinder appToken) {
        enforceSystemCaller();
        displayManager.releaseFreeform(appToken);
    }

    @Override
    public boolean ping() {
        enforceFrontendCaller();
        // need inputManager is not null
        return ysFreeformService.isRunning();
    }

    private void enforceFrontendCaller() {
        int callingUid = Binder.getCallingUid();
        if (callingUid == SYSTEM_UID) return;
        String[] packages = systemContext.getPackageManager().getPackagesForUid(callingUid);
        if (packages == null || (!Arrays.asList(packages).contains(CORE_PACKAGE)
                && !Arrays.asList(packages).contains(SIDEBAR_PACKAGE))) {
            throw new SecurityException("Caller is not an installed YS-Freeform frontend: uid=" + callingUid);
        }
    }

    private static void enforceSystemCaller() {
        if (Binder.getCallingUid() != SYSTEM_UID) {
            throw new SecurityException("Caller must be system_server");
        }
    }
}
