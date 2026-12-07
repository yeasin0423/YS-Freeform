// ILMOFreeformDisplayCallback.aidl
package com.ys.freeform;

/** {@hide} */
oneway interface ILMOFreeformDisplayCallback {
    void onDisplayPaused();
    void onDisplayResumed();
    void onDisplayStopped();
    void onDisplayAdd(int displayId);
}
