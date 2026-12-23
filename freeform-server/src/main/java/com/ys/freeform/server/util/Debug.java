package com.ys.freeform.server.util;

import android.annotation.SuppressLint;
import android.util.Log;

import java.io.FileWriter;

public class Debug {
    private static final String MAIN_TAG = "YS-Freeform";
    // Same file the module truncates at every boot; keep transition diagnostics there so they
    // survive without needing a logcat capture.
    private static final String LOG_FILE = "/data/system/ys_freeform/ys-freeform.log";

    @SuppressLint("LogTagMismatch")
    public static void dlog(String tag, String msg) {
        if (Log.isLoggable(MAIN_TAG, Log.DEBUG)) {
            Log.d(tag, msg);
        }
    }

    /** Logs an important lifecycle/transition event to logcat and the persistent server log. */
    public static void slog(String tag, String msg) {
        Log.i(tag, msg);
        synchronized (Debug.class) {
            try (FileWriter writer = new FileWriter(LOG_FILE, true)) {
                writer.write("[YS-Freeform] " + tag + ": " + msg + "\n");
            } catch (Throwable ignored) {
            }
        }
    }
}
