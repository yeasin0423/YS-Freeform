// ILMOFreeformDisplayCallback.aidl
package com.ys.freeform;

/** {@hide} */
@PermissionManuallyEnforced
oneway interface ILMOFreeformDisplayCallback {
    void onDisplayPaused();
    void onDisplayResumed();
    void onDisplayStopped();
    void onDisplayAdd(int displayId);
}
