// IYSFreeformDisplayCallback.aidl
package com.ys.freeform;

/** {@hide} */
oneway interface IYSFreeformDisplayCallback {
    void onDisplayPaused();
    void onDisplayResumed();
    void onDisplayStopped();
    void onDisplayAdd(int displayId);
}
