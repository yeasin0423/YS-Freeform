package com.android.server.display;

import android.os.IBinder;

public class DisplayControl {
    public static IBinder createVirtualDisplay(String name, boolean secure,
            boolean optimizeForPower, String uniqueId, float requestedRefreshRate) {
        throw new RuntimeException("Stub!");
    }

    public static void destroyVirtualDisplay(IBinder displayToken) {
        throw new RuntimeException("Stub!");
    }
}
