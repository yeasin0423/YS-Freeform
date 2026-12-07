package com.ys.freeform.server;

import android.content.Context;
import android.os.Handler;
import android.os.IBinder;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.util.Log;

import com.v7878.zygisk.ZygoteLoader;

import java.io.FileWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/** System-server entrypoint. The adapter is registered with DisplayManagerService directly. */
public final class ZygoteMain {
    private static final String TAG = "YS-Freeform/ZygoteMain";
    private static final String LOG_FILE = "/data/system/ys_freeform/ys-freeform.log";
    private static final String DISPLAY_SERVICE = "display";
    private static final String SERVER_DEX = "/data/system/ys_freeform/freeform.dex";

    private ZygoteMain() {}

    // Zygote Loader invokes this no-argument entrypoint in selected processes.
    public static void main() {
        if (!ZygoteLoader.PACKAGE_SYSTEM_SERVER.equals(ZygoteLoader.getPackageName())) {
            return;
        }

        log("ZygoteMain started in " + ZygoteLoader.getPackageName());

        // ServiceManager.addService interception is unreliable on Android 16 because the
        // framework added new IServiceManager methods. Poll for the display service instead.
        new Thread(() -> {
            SystemClock.sleep(1000);
            while (true) {
                try {
                    IBinder displayBinder = ServiceManager.getService(DISPLAY_SERVICE);
                    if (displayBinder != null) {
                        try {
                            initialize(displayBinder);
                            log("Registered display adapter and Binder service");
                        } catch (Throwable error) {
                            logError("System-server integration failed", error);
                        }
                        return;
                    }
                } catch (Throwable error) {
                    logError("Waiting for display service", error);
                }
                SystemClock.sleep(500);
            }
        }, "YSFreeformInit").start();
    }

    private static void log(String message) {
        Log.i(TAG, message);
        try (FileWriter writer = new FileWriter(LOG_FILE, true)) {
            writer.write("[YS-Freeform] " + message + "\n");
        } catch (Throwable ignored) {
        }
    }

    private static void logError(String message, Throwable error) {
        Log.e(TAG, message, error);
        try (FileWriter writer = new FileWriter(LOG_FILE, true)) {
            writer.write("[YS-Freeform] ERROR: " + message + ": " + error + "\n");
        } catch (Throwable ignored) {
        }
    }

    private static void initialize(IBinder displayBinder) throws Exception {
        Field enclosingServiceField = displayBinder.getClass().getDeclaredField("this$0");
        enclosingServiceField.setAccessible(true);
        Object displayManagerService = enclosingServiceField.get(displayBinder);
        if (displayManagerService == null) {
            throw new IllegalStateException("Display service binder has no enclosing service");
        }

        ClassLoader classLoader = displayManagerService.getClass().getClassLoader();
        if (classLoader == null) {
            throw new IllegalStateException("DisplayManagerService classloader is unavailable");
        }
        classLoader.getClass().getMethod("addDexPath", String.class).invoke(classLoader, SERVER_DEX);

        Class<?> dmsClass = classLoader.loadClass("com.android.server.display.DisplayManagerService");
        Object syncRoot = getField(dmsClass, displayManagerService, "mSyncRoot");
        Context context = (Context) getField(dmsClass, displayManagerService, "mContext");
        Handler handler = (Handler) getField(dmsClass, displayManagerService, "mHandler");
        Object deviceRepository = getField(dmsClass, displayManagerService, "mDisplayDeviceRepo");
        Object logicalDisplayMapper = getField(dmsClass, displayManagerService, "mLogicalDisplayMapper");
        Handler uiHandler = (Handler) getField(dmsClass, displayManagerService, "mUiHandler");
        Object displayManagerFlags = getField(dmsClass, displayManagerService, "mFlags");

        Class<?> adapterClass = classLoader.loadClass(
                "com.android.server.display.YSFreeformDisplayAdapter");
        Object[] constructorArgs = {syncRoot, context, handler, deviceRepository,
                logicalDisplayMapper, uiHandler, displayManagerFlags};
        Constructor<?> adapterConstructor = findCompatibleConstructor(adapterClass, constructorArgs);
        Object adapter = adapterConstructor.newInstance(constructorArgs);
        adapterClass.getMethod("registerLocked").invoke(adapter);

        Class<?> freeformServiceClass = classLoader.loadClass(
                "com.ys.freeform.server.YSFreeformService");
        Object freeformService = freeformServiceClass
                .getConstructor(adapterClass).newInstance(adapter);
        Class<?> uiServiceClass = classLoader.loadClass(
                "com.ys.freeform.server.YSFreeformUIService");
        Object uiService = uiServiceClass.getConstructor(Context.class, adapterClass, freeformServiceClass)
                .newInstance(context, adapter, freeformService);

        Class<?> holderClass = classLoader.loadClass(
                "com.ys.freeform.server.YSFreeformServiceHolder");
        holderClass.getMethod("init", uiServiceClass, freeformServiceClass)
                .invoke(null, uiService, freeformService);

        Log.i(TAG, "Registered YS-Freeform display adapter and Binder service");
    }

    private static Object getField(Class<?> owner, Object instance, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        Object value = field.get(instance);
        if (value == null) {
            throw new IllegalStateException("DisplayManagerService field is null: " + name);
        }
        return value;
    }

    private static Constructor<?> findCompatibleConstructor(Class<?> type, Object[] args)
            throws NoSuchMethodException {
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            Class<?>[] parameterTypes = constructor.getParameterTypes();
            if (parameterTypes.length != args.length) {
                continue;
            }
            boolean compatible = true;
            for (int i = 0; i < parameterTypes.length; i++) {
                if (args[i] == null || !parameterTypes[i].isInstance(args[i])) {
                    compatible = false;
                    break;
                }
            }
            if (compatible) {
                constructor.setAccessible(true);
                return constructor;
            }
        }
        throw new NoSuchMethodException("No compatible " + type.getName() + " constructor for "
                + args.length + " system-server arguments");
    }
}
