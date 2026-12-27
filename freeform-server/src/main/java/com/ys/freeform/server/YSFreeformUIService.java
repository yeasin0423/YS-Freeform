package com.ys.freeform.server;

import static android.os.Process.SYSTEM_UID;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.ServiceManager;
import android.util.DisplayMetrics;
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
    private static final String ACTION_OPEN_SIDEBAR = "com.ys.sidebar.OPEN_SIDEBAR";

    private Context systemContext = null;
    private YSFreeformDisplayAdapter displayManager = null;
    private YSFreeformService ysFreeformService = null;
    private volatile SidebarDialogGuard sidebarDialogGuard = null;
    /** Resolved once; the three-finger gesture must not treat the launcher as an app to float. */
    private String homePackage = null;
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
            sidebarDialogGuard = SidebarDialogGuard.start(systemContext, handler);
        } catch (Throwable error) {
            Log.w(TAG, "could not start the permission dialog guard", error);
        }
        try {
            ServiceManager.addService(SERVICE_NAME, this);
            Log.i(TAG, "add SystemService: " + ServiceManager.getService(SERVICE_NAME));
        } catch (Exception e) {
            Log.e(TAG, "add " + SERVICE_NAME + " service failed: " + e);
        }
        startGestureDetection(0);
    }

    /**
     * Prefer the input filter: it is the only mechanism that can keep the three-finger swipe from
     * reaching the app. If another component (typically accessibility) already owns the single
     * filter slot, fall back to the read-only gesture monitor so the feature still works.
     *
     * <p>The input service is published later than the display service, so retry until its binder
     * is available. This only exists to avoid a startup ordering dependency, not because
     * detection is expected to fail on a healthy boot.
     */
    private void startGestureDetection(int attempt) {
        if (FreeformInputFilter.isInstalled()) return;
        if (FreeformGestureMonitor.isRunning()) return;
        int result = FreeformInputFilter.install(
                systemContext, handler, this::startForegroundInFreeform,
                this::openSidebarFromGesture,
                () -> startGestureDetection(0));
        if (result == FreeformInputFilter.INSTALLED) {
            Log.i(TAG, "three-finger gesture input filter started");
            return;
        }
        if (result == FreeformInputFilter.BLOCKED) {
            startGestureMonitor(0);
            return;
        }
        // The framework services are still coming up. Keep retrying the filter: the monitor only
        // sees a copy of the gesture, so it must stay a fallback for the blocked-slot case.
        if (attempt >= 30) {
            Log.w(TAG, "the input filter could not be installed; using the monitor");
            startGestureMonitor(0);
            return;
        }
        handler.postDelayed(() -> startGestureDetection(attempt + 1), 1000);
    }

    /**
     * Fallback used only when another component owns the input-filter slot. The monitor receives
     * a copy of the dispatch, so the app underneath still sees the swipe.
     */
    private void startGestureMonitor(int attempt) {
        if (FreeformGestureMonitor.isRunning()) return;
        SystemServiceHolder.init();
        if (SystemServiceHolder.inputManagerService != null) {
            if (FreeformGestureMonitor.start(systemContext, handler, this)) {
                Log.i(TAG, "three-finger gesture monitor started (fallback)");
                return;
            }
        }
        if (attempt >= 30) {
            Log.w(TAG, "three-finger gesture detection could not start");
            return;
        }
        handler.postDelayed(() -> startGestureMonitor(attempt + 1), 1000);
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
     * Moves the top app on the default display into a freeform window. Called on the UI handler by
     * the three-finger gesture monitor, so the caller is system_server itself and there is no
     * frontend uid to check.
     */
    public void startForegroundInFreeform() {
        Context context = systemContext;
        if (context == null) return;
        try {
            // The floating frame is an overlay on the default display, so the "top task" there is
            // not the app inside the frame. Never stack a second freeform window on top of it.
            if (FreeformWindowManager.hasWindow()) return;
            SystemServiceHolder.init();
            if (SystemServiceHolder.activityTaskManager == null) return;
            List<ActivityManager.RunningTaskInfo> tasks = SystemServiceHolder.activityTaskManager
                    .getTasks(5, false, false, Display.DEFAULT_DISPLAY);
            if (tasks == null) return;
            for (ActivityManager.RunningTaskInfo task : tasks) {
                if (task == null) continue;
                if (readIntField(task, "displayId", Display.DEFAULT_DISPLAY)
                        != Display.DEFAULT_DISPLAY) {
                    continue;
                }
                // The first task on the default display is the app the user is actually looking
                // at. If it is the launcher, System UI, android or one of our apps, consume the
                // gesture and stop here: falling through to older recent tasks opened something
                // the user was not looking at. This is what made the swipe appear to work on the
                // home screen by floating an app from behind it.
                Object topActivity = readField(task, "topActivity");
                if (!(topActivity instanceof ComponentName)) return;
                ComponentName component = (ComponentName) topActivity;
                String packageName = component.getPackageName();
                if (isExcludedFromGesture(packageName) || isHomeTask(task)) {
                    Log.i(TAG, "gesture ignored: top task is " + packageName);
                    return;
                }
                int taskId = readIntField(task, "taskId", -1);
                if (taskId == -1) taskId = readIntField(task, "id", -1);
                if (taskId == -1) return;
                int userId = readIntField(task, "userId", 0);
                DisplayMetrics metrics = context.getResources().getDisplayMetrics();
                int width = Math.max(1, Math.round(metrics.widthPixels
                        * FreeformSettings.windowWidthPercent(context) / 100f));
                int height = Math.max(1, Math.round(metrics.heightPixels
                        * FreeformSettings.windowHeightPercent(context) / 100f));
                Log.i(TAG, "gesture: floating " + packageName + "/" + component.getClassName()
                        + " task=" + taskId + " user=" + userId);
                FreeformWindowManager.addWindow(handler, context, packageName,
                        component.getClassName(), userId, taskId, null,
                        width, height, metrics.densityDpi);
                return;
            }
        } catch (Throwable error) {
            Log.e(TAG, "startForegroundInFreeform failed", error);
        }
    }

    /**
     * The launcher, the system UI and our own apps have no task that should become a floating
     * window. The home package is resolved lazily because it can differ per device and user.
     */
    private boolean isExcludedFromGesture(String packageName) {
        if (packageName == null) return true;
        if (CORE_PACKAGE.equals(packageName) || SIDEBAR_PACKAGE.equals(packageName)) return true;
        if ("com.android.systemui".equals(packageName) || "android".equals(packageName)) {
            return true;
        }
        if (homePackage == null) {
            try {
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                ResolveInfo info = systemContext.getPackageManager()
                        .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
                homePackage = info != null && info.activityInfo != null
                        ? info.activityInfo.packageName : "";
            } catch (Throwable error) {
                Log.w(TAG, "could not resolve the home package", error);
                homePackage = "";
            }
        }
        return packageName.equals(homePackage);
    }

    /**
     * Some launchers use a package that is not returned as the default HOME activity (for example
     * a wallpaper or secondary activity), so also recognise the task's HOME base intent.
     */
    private static boolean isHomeTask(ActivityManager.RunningTaskInfo task) {
        Object value = readField(task, "baseIntent");
        if (!(value instanceof Intent)) return false;
        Intent baseIntent = (Intent) value;
        if (!Intent.ACTION_MAIN.equals(baseIntent.getAction())) return false;
        java.util.Set<String> categories = baseIntent.getCategories();
        return categories != null && categories.contains(Intent.CATEGORY_HOME);
    }

    private static int readIntField(Object target, String name, int fallback) {
        Object value = readField(target, name);
        return value instanceof Integer ? (Integer) value : fallback;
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

    @Override
    public void setSidebarGestureRegion(int side, int left, int top, int right, int bottom) {
        enforceFrontendCaller();
        SidebarEdgeGesture.update(side, left, top, right, bottom);
        SidebarDialogGuard guard = sidebarDialogGuard;
        if (guard != null) guard.onSidebarRegionPublished();
    }

    /**
     * Called on the UI handler when the input filter consumes a swipe from the narrow edge band
     * beside the sidebar handle. The sidebar service owns the overlay window and opens the panel.
     */
    private void openSidebarFromGesture() {
        try {
            Context context = systemContext;
            if (context == null) return;
            SidebarDialogGuard guard = sidebarDialogGuard;
            if (guard != null && guard.isSuppressed()) return;
            Intent intent = new Intent(ACTION_OPEN_SIDEBAR);
            intent.setPackage(SIDEBAR_PACKAGE);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            context.sendBroadcast(intent);
        } catch (Throwable error) {
            Log.w(TAG, "could not ask the sidebar to open", error);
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
