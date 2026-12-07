package android.os;

import java.util.Map;

/** Compile-time declarations only; runtime implementations come from Android. */
public final class ServiceManager {
    public static IBinder getService(String name) { throw new RuntimeException("Stub!"); }
    public static void addService(String name, IBinder service) { throw new RuntimeException("Stub!"); }
    public static void initServiceCache(Map<String, IBinder> cache) { throw new RuntimeException("Stub!"); }
}
