# Hidden framework APIs are compiled against compileOnly stubs; the real classes
# are provided by the device bootclasspath.
-dontwarn android.os.ServiceManager**

# Keep the small frontend and AIDL surface intact for release builds.
-keep class com.ys.freeform.** { *; }
-keep class * implements android.os.IInterface {*;}
