package com.android.server;

import android.os.Handler;

public class ServiceThread extends Thread {
    public ServiceThread(String name, int priority, boolean allowIo) {
        throw new RuntimeException("Stub!");
    }
    public Handler getThreadHandler() { throw new RuntimeException("Stub!"); }
    public Handler getHandler() { throw new RuntimeException("Stub!"); }
    public boolean quitSafely() { throw new RuntimeException("Stub!"); }
}
