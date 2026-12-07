package com.ys.freeform.server;

import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.util.Slog;

import com.github.kr328.magic.services.ServiceManagerProxy;
import com.github.kr328.zloader.ZygoteLoader;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;

/** System-server entrypoint. The adapter is registered with DisplayManagerService directly. */
public final class ZygoteMain {
    private static final String TAG = "YS-Freeform/ZygoteMain";
    private static final String DISPLAY_SERVICE = "display";
    private static final String SERVER_DEX = "/data/system/ys_freeform/freeform.dex";
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);

    private ZygoteMain() {}

    // Zygote Loader invokes this no-argument entrypoint in selected processes.
    public static void main() {
        if (!ZygoteLoader.PACKAGE_SYSTEM_SERVER.equals(ZygoteLoader.getPackageName())) {
            return;
        }

        try {
            ServiceManagerProxy.install(new ServiceManagerProxy.Interceptor() {
                @Override
                public Binder addService(String name, Binder service) {
                    if (DISPLAY_SERVICE.equals(name) && INITIALIZED.compareAndSet(false, true)) {
                        try {
                            initialize(service);
                        } catch (Throwable error) {
                            INITIALIZED.set(false);
                            Slog.e(TAG, "System-server integration failed; freeform stays unavailable", error);
                        }
                    }
                    return super.addService(name, service);
                }
            });
            Slog.i(TAG, "Installed display-service registration interceptor");
        } catch (Throwable error) {
            Slog.e(TAG, "Could not install Zygisk service-manager interceptor", error);
        }
    }

    private static void initialize(Binder displayBinder) throws Exception {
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
                "com.android.server.display.LMOFreeformDisplayAdapter");
        Object[] constructorArgs = {syncRoot, context, handler, deviceRepository,
                logicalDisplayMapper, uiHandler, displayManagerFlags};
        Constructor<?> adapterConstructor = findCompatibleConstructor(adapterClass, constructorArgs);
        Object adapter = adapterConstructor.newInstance(constructorArgs);
        adapterClass.getMethod("registerLocked").invoke(adapter);

        Class<?> freeformServiceClass = classLoader.loadClass(
                "com.ys.freeform.server.LMOFreeformService");
        Object freeformService = freeformServiceClass
                .getConstructor(adapterClass).newInstance(adapter);
        Class<?> uiServiceClass = classLoader.loadClass(
                "com.ys.freeform.server.LMOFreeformUIService");
        Object uiService = uiServiceClass.getConstructor(Context.class, adapterClass, freeformServiceClass)
                .newInstance(context, adapter, freeformService);

        Class<?> holderClass = classLoader.loadClass(
                "com.ys.freeform.server.LMOFreeformServiceHolder");
        holderClass.getMethod("init", uiServiceClass, freeformServiceClass)
                .invoke(null, uiService, freeformService);

        Slog.i(TAG, "Registered YS-Freeform display adapter and Binder service");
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
