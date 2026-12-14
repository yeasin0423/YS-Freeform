package com.ys.freeform.server;

import android.content.pm.ActivityInfo;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps apps from restarting when their task is moved between the default display and a freeform
 * display.
 *
 * <p>WindowManager builds each display's {@link android.content.res.Configuration} from the input
 * devices that can dispatch to that display. The freeform display has no such physical device, so
 * its configuration is reported with {@code touchscreen=NOTOUCH} while the default display reports
 * {@code touchscreen=FINGER}. Moving a task between the two displays therefore contains
 * {@link ActivityInfo#CONFIG_TOUCHSCREEN}, and every activity that does not list that bit in
 * {@code android:configChanges} is recreated.</p>
 *
 * <p>The freeform display is also sized to the floating window's shape rather than to the physical
 * screen, so the move changes {@code screenWidthDp}/{@code screenHeightDp} as well. An app whose
 * size-qualified resources cross one of its size buckets (or that keeps a {@code screenSize}
 * handler) would be relaunched for that change too, which is the splash/reload seen when the app
 * enters or leaves the floating window.</p>
 *
 * <p>Marking these bits as handled on the live {@code ActivityRecord}s of the task before it moves
 * keeps the same process and activity instance. The activities still receive
 * {@code onConfigurationChanged} with the new metrics, exactly like a multi-window resize; they
 * just are not torn down and recreated.</p>
 */
public final class ActivityRelaunchGuard {
    private static final String TAG = "YS-Freeform/ActivityRelaunchGuard";
    private static final int MATCH_ATTACHED_TASK_ONLY = 0;
    /**
     * Configuration fields that change when a task moves between the default display and the
     * differently sized freeform display. Handling all of them keeps the activity instance alive;
     * {@code onConfigurationChanged} still receives the new values.
     */
    private static final int DISPLAY_MOVE_CONFIG_CHANGES =
            ActivityInfo.CONFIG_TOUCHSCREEN
                    | ActivityInfo.CONFIG_SCREEN_SIZE
                    | ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE
                    | ActivityInfo.CONFIG_SCREEN_LAYOUT;

    private ActivityRelaunchGuard() {
    }

    /**
     * Marks the configuration fields that a display move changes as handled on every activity of
     * {@code taskId}, so the following move does not relaunch them.
     */
    public static void markDisplayMoveHandled(int taskId) {
        if (taskId < 0) {
            return;
        }
        try {
            Object activityTaskManager = resolveActivityTaskManager();
            if (activityTaskManager == null) {
                Log.w(TAG, "activity task manager is not available yet");
                return;
            }
            // ActivityRecord.shouldRelaunchLocked expects to run with the window manager lock
            // held. Reentrant locking makes this safe from both listener and Binder threads.
            Field lockField = findField(activityTaskManager.getClass(), "mGlobalLock");
            Object lock = null;
            if (lockField != null) {
                lockField.setAccessible(true);
                lock = lockField.get(activityTaskManager);
            }
            if (lock != null) {
                synchronized (lock) {
                    markLocked(activityTaskManager, taskId);
                }
            } else {
                markLocked(activityTaskManager, taskId);
            }
        } catch (Throwable error) {
            // This runs inside system_server: never let a best-effort guard take the process down.
            Log.w(TAG, "could not mark display move as handled for task " + taskId, error);
        }
    }

    /**
     * {@link SystemServiceHolder} talks to the service through its Binder interface. That can be a
     * proxy, which is useless for reflection, so prefer the in-process service behind
     * {@code ActivityTaskManagerInternal.LocalService}.
     */
    private static Object resolveActivityTaskManager() {
        try {
            Class<?> internalType =
                    Class.forName("com.android.server.wm.ActivityTaskManagerInternal");
            Object localService = com.android.server.LocalServices.getService(internalType);
            if (localService != null) {
                Object service = getField(localService, "this$0");
                if (service != null) {
                    return service;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "could not resolve ActivityTaskManagerService", error);
        }
        Object direct = SystemServiceHolder.activityTaskManager;
        if (direct != null
                && "ActivityTaskManagerService".equals(direct.getClass().getSimpleName())) {
            return direct;
        }
        return null;
    }

    private static void markLocked(Object activityTaskManager, int taskId) throws Exception {
        Object root = getField(activityTaskManager, "mRootWindowContainer");
        if (root == null) {
            Log.w(TAG, "root window container is unavailable");
            return;
        }
        Method anyTaskForId = findMethod(root.getClass(), "anyTaskForId", int.class, int.class);
        if (anyTaskForId == null) {
            Log.w(TAG, "anyTaskForId(int, int) is unavailable");
            return;
        }
        anyTaskForId.setAccessible(true);
        Object task = anyTaskForId.invoke(root, taskId, MATCH_ATTACHED_TASK_ONLY);
        if (task == null) {
            Log.w(TAG, "task " + taskId + " is not attached");
            return;
        }

        List<Object> activities = new ArrayList<>();
        collectActivities(task, activities);
        int marked = 0;
        for (Object activity : activities) {
            Object info = getField(activity, "info");
            if (info instanceof ActivityInfo) {
                ((ActivityInfo) info).configChanges |= DISPLAY_MOVE_CONFIG_CHANGES;
                marked++;
            }
        }
        Log.i(TAG, "task " + taskId + ": display move marked handled on " + marked + " activities");
    }

    private static void collectActivities(Object container, List<Object> out) throws Exception {
        Field childrenField = findField(container.getClass(), "mChildren");
        if (childrenField == null) {
            return;
        }
        childrenField.setAccessible(true);
        Object children = childrenField.get(container);
        if (!(children instanceof Iterable)) {
            return;
        }
        for (Object child : (Iterable<?>) children) {
            if (child == null) {
                continue;
            }
            if ("ActivityRecord".equals(child.getClass().getSimpleName())) {
                out.add(child);
            } else {
                // Tasks and task fragments are containers as well.
                collectActivities(child, out);
            }
        }
    }

    private static Object getField(Object instance, String name) throws Exception {
        Field field = findField(instance.getClass(), name);
        if (field == null) {
            return null;
        }
        field.setAccessible(true);
        return field.get(instance);
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, parameterTypes);
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }
}
