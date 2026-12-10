package com.ys.freeform.server;

import static android.os.Process.SYSTEM_UID;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.ServiceManager;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import java.util.Arrays;
import java.util.List;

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
        // The input/window services may not exist yet when the display service is first seen.
        SystemServiceHolder.init();
        // The sidebar only knows the app, not its task. Reuse an existing task from the main
        // display so moving into freeform is a task/display change instead of a fresh launch.
        // A fresh launch is what dropped browser pages and chat context.
        if (taskId == -1 && pendingIntent == null) {
            taskId = findExistingTask(packageName, userId);
        }
        Log.d(TAG, "startAppInYSFreeform: " + packageName + "/" + activityName + ", taskId=" + taskId);
        try {
            FreeformWindowManager.addWindow(
                    handler, systemContext,
                    packageName, activityName, userId, taskId, pendingIntent,
                    width, height, densityDpi);
        } catch (Throwable error) {
            // Binder entry points must not throw into system_server's binder threads.
            Log.e(TAG, "startAppInFreeform failed", error);
        }
    }

    /**
     * Finds the most recent task for {@code packageName} on the main display. The task id is a
     * hidden field on some releases, so read the descriptor reflectively and fall back to the
     * deprecated {@code id} field.
     */
    private static int findExistingTask(String packageName, int userId) {
        try {
            List<ActivityManager.RunningTaskInfo> tasks = SystemServiceHolder.activityTaskManager
                    .getTasks(100, false, false, Display.DEFAULT_DISPLAY);
            if (tasks == null) return -1;
            for (ActivityManager.RunningTaskInfo task : tasks) {
                if (task == null) continue;
                Object taskUser = readField(task, "userId");
                if (taskUser instanceof Integer && userId >= 0 && (Integer) taskUser != userId) continue;
                ComponentName top = (ComponentName) readField(task, "topActivity");
                if (top == null || !packageName.equals(top.getPackageName())) continue;
                Object id = readField(task, "taskId");
                if (!(id instanceof Integer)) id = readField(task, "id");
                if (id instanceof Integer) {
                    Log.i(TAG, "reusing task " + id + " for " + packageName);
                    return (Integer) id;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "could not look up an existing task for " + packageName, error);
        }
        return -1;
    }

    private static Object readField(Object target, String name) {
        try {
            return target.getClass().getField(name).get(target);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @Override
    public void removeFreeform(String freeformId) {
        enforceFrontendCaller();
        try {
            FreeformWindowManager.removeWindow(freeformId, true /*close*/);
        } catch (Throwable error) {
            Log.e(TAG, "removeFreeform failed", error);
        }
    }

    @Override
    public void createFreeformInUser(
            String name, int width, int height, int densityDpi, float refreshRate,
            long presentationDeadlineNanos, boolean secure, boolean ownContentOnly,
            boolean shouldShowSystemDecorations, Surface surface,
            IYSFreeformDisplayCallback callback
    ) {
        enforceSystemCaller();
        try {
            displayManager.createFreeformLocked(
                    name, callback,
                    width, height, densityDpi,
                    secure, ownContentOnly, shouldShowSystemDecorations,
                    surface, refreshRate, presentationDeadlineNanos
            );
        } catch (Throwable error) {
            Log.e(TAG, "createFreeformInUser failed", error);
        }
    }

    @Override
    public void resizeFreeform(IBinder appToken, int width, int height, int densityDpi) {
        enforceSystemCaller();
        try {
            displayManager.resizeFreeform(appToken, width, height, densityDpi);
        } catch (Throwable error) {
            Log.e(TAG, "resizeFreeform failed", error);
        }
    }

    @Override
    public void releaseFreeform(IBinder appToken) {
        enforceSystemCaller();
        try {
            displayManager.releaseFreeform(appToken);
        } catch (Throwable error) {
            Log.e(TAG, "releaseFreeform failed", error);
        }
    }

    @Override
    public boolean ping() {
        enforceFrontendCaller();
        // need inputManager is not null
        return ysFreeformService.isRunning();
    }

    @Override
    public void prepareSystemOverlay() {
        enforceFrontendCaller();
        // Acquiring the window manager's global lock must not run on the caller's main thread:
        // the caller is the sidebar or the core app, and blocking its binder reply while
        // system_server holds the lock can deadlock the system.
        final Handler target = handler;
        Runnable task = () -> {
            try {
                SystemOverlaySupport.allowSystemApplicationOverlay(systemContext);
            } catch (Throwable error) {
                Log.e(TAG, "prepareSystemOverlay failed", error);
            }
        };
        if (target == null || !target.post(task)) {
            task.run();
        }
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
