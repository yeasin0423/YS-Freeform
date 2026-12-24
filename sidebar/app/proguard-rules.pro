# Hidden framework APIs are compiled against compileOnly stubs; the real classes
# are provided by the device bootclasspath.
-dontwarn android.app.IActivityManager**
-dontwarn android.app.IUserSwitchObserver**
-dontwarn android.app.UserSwitchObserver**
-dontwarn android.app.prediction.**
-dontwarn android.os.HandlerExecutor**
-dontwarn android.os.ServiceManager**
-dontwarn com.android.internal.policy.SystemBarUtils**

# Hidden framework callbacks are dispatched by name from classes R8 cannot inspect.
-keep class com.ys.sidebar.service.SidebarService$* { *; }
-keep class com.ys.sidebar.service.ServiceViewModel$* { *; }
-keep class com.ys.sidebar.ui.sidebar.SidebarSettingsViewModel$* { *; }
-keepclassmembers class * {
    public void onUserSwitchComplete(int);
    public void onTargetsAvailable(java.util.List);
}
