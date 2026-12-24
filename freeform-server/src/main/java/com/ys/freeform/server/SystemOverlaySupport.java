package com.ys.freeform.server;

import android.content.Context;
import android.os.IBinder;
import android.os.ServiceManager;
import android.util.Log;

import com.android.server.LocalServices;
import com.android.server.wm.WindowManagerInternal;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Makes the sidebar's overlay windows survive the "hide non-system overlays" flag that Settings
 * and other system screens set. {@code SYSTEM_APPLICATION_OVERLAY} is a signature permission, so
 * a regular app cannot request it; instead the system-server process (which already has it) marks
 * the sidebar's window sessions as being allowed to create system application overlays.
 *
 * <p>The sidebar adds its windows with {@code PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY}. Window
 * manager only honours that flag when the owning session has {@code
 * mCanCreateSystemApplicationOverlay}, which the framework normally only sets for callers holding
 * the signature permission. The field is set reflectively here, immediately after the sidebar adds
 * (or re-adds) a window.
 */
public final class SystemOverlaySupport {

    private static final String TAG = "YS-Freeform/SystemOverlaySupport";
    private static final String[] PACKAGES = {"com.ys.freeform", "com.ys.sidebar"};
    private static final int PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY = 1 << 3;

    private SystemOverlaySupport() {}

    public static void allowSystemApplicationOverlay(Context context) {
        try {
            Object windowManagerService = findWindowManagerService();
            if (windowManagerService == null) return;

            Set<Integer> uids = new HashSet<>();
            for (String packageName : PACKAGES) {
                try {
                    int uid = context.getPackageManager().getPackageUid(packageName, 0);
                    if (uid >= 0) uids.add(uid);
                } catch (Exception ignored) {
                    // Package not installed for this user.
                }
            }
            if (uids.isEmpty()) return;

            Field lockField = findField(windowManagerService.getClass(), "mGlobalLock");
            Object lock = lockField == null ? null : lockField.get(windowManagerService);
            synchronized (lock == null ? windowManagerService : lock) {
                // Unhide first, while the sessions are still marked as regular overlays. The
                // exemption check returns before touching the window's hidden flag, so setting
                // the session flag first would leave an already-hidden window hidden.
                try {
                    showExistingOverlays(windowManagerService, uids);
                } catch (Throwable error) {
                    Log.w(TAG, "could not re-show the sidebar overlay", error);
                }
                exemptSessions(windowManagerService, uids);
            }
        } catch (Throwable error) {
            Log.w(TAG, "could not exempt the sidebar overlay from Settings", error);
        }
    }

    /**
     * Resolves the real {@code WindowManagerService} object. From inside system_server the
     * service-manager binder can be a remote proxy, whose fields cannot be reflected; the
     * window-manager local service, on the other hand, is an inner class of WindowManagerService
     * and points back to it through {@code this$0}.
     */
    private static Object findWindowManagerService() {
        Object local = LocalServices.getService(WindowManagerInternal.class);
        if (local != null) {
            Object outer = readField(local, "this$0");
            if (outer != null) return outer;
        }
        IBinder binder = ServiceManager.getService(Context.WINDOW_SERVICE);
        if (binder != null && !binder.getClass().getName().contains("$Proxy")) {
            return binder;
        }
        return null;
    }

    /**
     * Must be called with the window manager's global lock held.
     */
    private static void showExistingOverlays(Object windowManagerService, Set<Integer> uids)
            throws ReflectiveOperationException {
        Field mapField = findField(windowManagerService.getClass(), "mWindowMap");
        if (mapField == null) return;
        Object value = mapField.get(windowManagerService);
        if (!(value instanceof Map)) return;

        Method hideIfNeeded = null;
        for (Object window : ((Map<?, ?>) value).values()) {
            if (window == null) continue;
            Object ownerUid = readField(window, "mOwnerUid");
            if (!(ownerUid instanceof Integer) || !uids.contains(ownerUid)) continue;
            Object attrs = readField(window, "mAttrs");
            Object privateFlags = attrs == null ? null : readField(attrs, "privateFlags");
            if (!(privateFlags instanceof Integer)
                    || (((Integer) privateFlags) & PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY) == 0) {
                continue;
            }
            if (hideIfNeeded == null) {
                hideIfNeeded = findMethod(window.getClass(),
                        "setForceHideNonSystemOverlayWindowIfNeeded", boolean.class);
            }
            if (hideIfNeeded != null) {
                hideIfNeeded.invoke(window, false);
            }
        }
    }

    /**
     * Must be called with the window manager's global lock held.
     */
    private static void exemptSessions(Object windowManagerService, Set<Integer> uids)
            throws ReflectiveOperationException {
        Field sessionsField = findField(windowManagerService.getClass(), "mSessions");
        if (sessionsField == null) return;
        Object value = sessionsField.get(windowManagerService);
        // mSessions is an ArraySet<Session>; it is a Collection, so it needs no hidden-API type.
        if (!(value instanceof Iterable)) return;

        Field flagField = null;
        for (Object session : (Iterable<?>) value) {
            if (session == null) continue;
            Object uid = readField(session, "mUid");
            if (!(uid instanceof Integer) || !uids.contains(uid)) continue;
            if (flagField == null) {
                flagField = findField(session.getClass(), "mCanCreateSystemApplicationOverlay");
                if (flagField == null) return;
                flagField.setAccessible(true);
            }
            if (Boolean.TRUE.equals(flagField.get(session))) continue;
            flagField.set(session, Boolean.TRUE);
            Log.i(TAG, "exempted overlay session for uid=" + uid);
        }
    }

    private static Object readField(Object target, String name) {
        Field field = findField(target.getClass(), name);
        if (field == null) return null;
        try {
            return field.get(target);
        } catch (IllegalAccessException ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // Look in the superclass.
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameters) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameters);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // Look in the superclass.
            }
        }
        return null;
    }
}
