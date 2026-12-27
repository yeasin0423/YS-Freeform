package com.ys.freeform.server;

import android.app.ActivityManager.RunningTaskInfo;
import android.app.ITaskStackListener;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.util.Log;
import android.view.Display;
import android.window.TaskSnapshot;

import com.ys.freeform.server.util.Debug;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Hides the sidebar handle while a runtime permission prompt is showing.
 *
 * <p>PermissionController sets HIDE_NON_SYSTEM_OVERLAY_WINDOWS on its prompt, which normally hides
 * application overlays. The sidebar overlay is deliberately exempted so it stays visible over
 * Settings, so without this guard the handle would also sit over the prompt and leave the prompt
 * ignoring touches. The wider input-filter band beside the handle would likewise still intercept
 * edge gestures. Both are suspended while the top task is PermissionController and restored when
 * it closes.
 *
 * <p>Permission prompts requested by an app in a freeform window appear on that window's virtual
 * display, so the freeform displays are also watched while they are alive.
 */
public final class SidebarDialogGuard extends ITaskStackListener.Stub {
    private static final String TAG = "YS-Freeform/SidebarDialogGuard";
    private static final String SIDEBAR_PACKAGE = "com.ys.sidebar";
    private static final String ACTION_SET_SUPPRESSED = "com.ys.sidebar.SET_SIDEBAR_SUPPRESSED";
    private static final String EXTRA_SUPPRESSED = "suppressed";
    private static final long REFRESH_DELAY_MS = 30L;
    private static final long SUPPRESSED_POLL_MS = 250L;
    private static final Set<Integer> freeformDisplays = new CopyOnWriteArraySet<>();

    private final Context context;
    private final Handler handler;
    private volatile boolean suppressed;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            Boolean dialog = isPermissionDialogTop();
            if (dialog != null) {
                applySuppressed(dialog.booleanValue());
            }
            if (suppressed) {
                handler.postDelayed(this, SUPPRESSED_POLL_MS);
            }
        }
    };

    private SidebarDialogGuard(Context context, Handler handler) {
        this.context = context;
        this.handler = handler;
    }

    static SidebarDialogGuard start(Context context, Handler handler) {
        SidebarDialogGuard guard = new SidebarDialogGuard(context, handler);
        guard.register();
        return guard;
    }

    /** Adds a freeform display whose top task may host a runtime permission prompt. */
    public static void registerDisplay(int displayId) {
        if (displayId < 0 || displayId == Display.DEFAULT_DISPLAY) return;
        freeformDisplays.add(displayId);
    }

    public static void unregisterDisplay(int displayId) {
        freeformDisplays.remove(displayId);
    }

    private void register() {
        SystemServiceHolder.init();
        if (SystemServiceHolder.activityTaskManager == null) {
            Log.w(TAG, "activity task manager unavailable; permission prompt guard disabled");
            return;
        }
        try {
            SystemServiceHolder.activityTaskManager.registerTaskStackListener(this);
            scheduleRefresh();
        } catch (Throwable error) {
            Log.w(TAG, "could not watch the task stack", error);
        }
    }

    /** Called when the sidebar publishes any handle region update. */
    void onSidebarRegionPublished() {
        handler.post(() -> {
            if (suppressed) {
                // The sidebar may have just restarted while a prompt was already visible.
                sendSuppressedBroadcast(true);
            }
            scheduleRefresh();
        });
    }

    boolean isSuppressed() {
        return suppressed;
    }

    private synchronized void scheduleRefresh() {
        handler.removeCallbacks(refreshRunnable);
        handler.postDelayed(refreshRunnable, REFRESH_DELAY_MS);
    }

    private void applySuppressed(boolean value) {
        if (suppressed == value) return;
        suppressed = value;
        SidebarEdgeGesture.setSuspended(value);
        sendSuppressedBroadcast(value);
        Debug.slog(TAG, value
                ? "permission prompt shown; suspending sidebar handle"
                : "permission prompt closed; restoring sidebar handle");
    }

    private Boolean isPermissionDialogTop() {
        try {
            SystemServiceHolder.init();
            if (SystemServiceHolder.activityTaskManager == null) return null;
            if (isPermissionDialogOnDisplay(Display.DEFAULT_DISPLAY)) return Boolean.TRUE;
            for (Integer displayId : freeformDisplays) {
                if (displayId != null && isPermissionDialogOnDisplay(displayId.intValue())) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        } catch (Throwable error) {
            Log.w(TAG, "could not inspect the top task", error);
            return null;
        }
    }

    private static boolean isPermissionDialogOnDisplay(int displayId) {
        try {
            List<RunningTaskInfo> tasks = SystemServiceHolder.activityTaskManager
                    .getTasks(1, false, false, displayId);
            if (tasks == null || tasks.isEmpty()) return false;
            RunningTaskInfo task = tasks.get(0);
            return task != null && isPermissionDialog(task);
        } catch (Throwable ignored) {
            // A display may have gone away between the snapshot and the query.
            return false;
        }
    }

    private static boolean isPermissionDialog(RunningTaskInfo task) {
        Object value = readField(task, "topActivity");
        if (!(value instanceof ComponentName)) return false;
        ComponentName component = (ComponentName) value;
        String packageName = component.getPackageName();
        String className = component.getClassName();
        String pkg = packageName == null ? "" : packageName.toLowerCase(Locale.ROOT);
        String cls = className == null ? "" : className.toLowerCase(Locale.ROOT);
        return pkg.contains("permissioncontroller")
                || cls.contains("grantpermissions")
                || cls.contains("permissiondialog")
                || (pkg.contains("packageinstaller") && cls.contains("permission"));
    }

    private static Object readField(Object target, String name) {
        try {
            return target.getClass().getField(name).get(target);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private void sendSuppressedBroadcast(boolean value) {
        try {
            Intent intent = new Intent(ACTION_SET_SUPPRESSED);
            intent.setPackage(SIDEBAR_PACKAGE);
            intent.putExtra(EXTRA_SUPPRESSED, value);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            context.sendBroadcast(intent);
        } catch (Throwable error) {
            Log.w(TAG, "could not notify the sidebar about permission dialog state", error);
        }
    }

    @Override
    public void onTaskStackChanged() {
        scheduleRefresh();
    }

    @Override
    public void onActivityPinned(
            String packageName, int userId, int taskId, int stackId) {}

    @Override
    public void onActivityUnpinned() {}

    @Override
    public void onActivityRestartAttempt(
            RunningTaskInfo task,
            boolean homeTaskVisible,
            boolean clearedTask,
            boolean wasVisible) {
        scheduleRefresh();
    }

    @Override
    public void onActivityForcedResizable(String packageName, int taskId, int reason) {}

    @Override
    public void onActivityDismissingDockedTask() {}

    @Override
    public void onActivityLaunchOnSecondaryDisplayFailed(
            RunningTaskInfo taskInfo, int requestedDisplayId) {}

    @Override
    public void onActivityLaunchOnSecondaryDisplayRerouted(
            RunningTaskInfo taskInfo, int requestedDisplayId) {}

    @Override
    public void onTaskCreated(int taskId, ComponentName componentName) {
        scheduleRefresh();
    }

    @Override
    public void onTaskRemoved(int taskId) {
        scheduleRefresh();
    }

    @Override
    public void onTaskMovedToFront(RunningTaskInfo taskInfo) {
        scheduleRefresh();
    }

    @Override
    public void onTaskDescriptionChanged(RunningTaskInfo taskInfo) {
        scheduleRefresh();
    }

    @Override
    public void onActivityRequestedOrientationChanged(int taskId, int requestedOrientation) {}

    @Override
    public void onTaskRemovalStarted(RunningTaskInfo taskInfo) {
        scheduleRefresh();
    }

    @Override
    public void onTaskProfileLocked(RunningTaskInfo taskInfo, int userId) {}

    @Override
    public void onTaskSnapshotChanged(int taskId, TaskSnapshot snapshot) {}

    @Override
    public void onBackPressedOnTaskRoot(RunningTaskInfo taskInfo) {}

    @Override
    public void onTaskDisplayChanged(int taskId, int newDisplayId) {
        scheduleRefresh();
    }

    @Override
    public void onRecentTaskListUpdated() {}

    @Override
    public void onRecentTaskListFrozenChanged(boolean frozen) {}

    @Override
    public void onRecentTaskRemovedForAddTask(int taskId) {}

    @Override
    public void onTaskFocusChanged(int taskId, boolean focused) {
        scheduleRefresh();
    }

    @Override
    public void onTaskRequestedOrientationChanged(int taskId, int requestedOrientation) {}

    @Override
    public void onActivityRotation(int displayId) {}

    @Override
    public void onTaskMovedToBack(RunningTaskInfo taskInfo) {
        scheduleRefresh();
    }

    @Override
    public void onLockTaskModeChanged(int mode) {}

    @Override
    public void onTaskSnapshotInvalidated(int taskId) {}
}
