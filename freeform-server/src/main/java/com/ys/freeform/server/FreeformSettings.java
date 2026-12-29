package com.ys.freeform.server;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

/**
 * User-tunable freeform settings. The sidebar app writes them into {@link Settings.Global} with
 * its WRITE_SECURE_SETTINGS permission (granted at boot by service.sh), so code running inside
 * system_server can read them without holding a binder link to the sidebar.
 *
 * Keep the keys and defaults in sync with
 * `sidebar/app/src/main/java/com/ys/sidebar/ui/sidebar/FreeformSettings.kt`.
 */
public final class FreeformSettings {
    private static final String TAG = "YS-Freeform/FreeformSettings";

    public static final String KEY_GESTURE_ENABLED = "ys_freeform_gesture_enabled";
    public static final String KEY_GESTURE_POINTERS = "ys_freeform_gesture_pointers";
    public static final String KEY_GESTURE_DISTANCE_DP = "ys_freeform_gesture_distance_dp";
    public static final String KEY_GESTURE_DURATION_MS = "ys_freeform_gesture_duration_ms";
    public static final String KEY_WINDOW_WIDTH_PERCENT = "ys_freeform_window_width_percent";
    public static final String KEY_WINDOW_HEIGHT_PERCENT = "ys_freeform_window_height_percent";
    public static final String KEY_PANEL_WIDTH_DP = "ys_freeform_panel_width_dp";
    public static final String KEY_PANEL_HEIGHT_DP = "ys_freeform_panel_height_dp";
    public static final String KEY_PANEL_ICON_SIZE_DP = "ys_freeform_panel_icon_size_dp";
    public static final String KEY_PILL_HEIGHT_DP = "ys_freeform_pill_height_dp";
    public static final String KEY_PILL_THICKNESS_DP = "ys_freeform_pill_thickness_dp";

    public static final boolean DEFAULT_GESTURE_ENABLED = true;
    public static final int DEFAULT_GESTURE_POINTERS = 3;
    public static final int DEFAULT_GESTURE_DISTANCE_DP = 120;
    public static final int DEFAULT_GESTURE_DURATION_MS = 700;
    public static final int DEFAULT_WINDOW_WIDTH_PERCENT = 60;
    public static final int DEFAULT_WINDOW_HEIGHT_PERCENT = 53;
    public static final int DEFAULT_PANEL_WIDTH_DP = 60;
    public static final int DEFAULT_PANEL_HEIGHT_DP = 150;
    public static final int DEFAULT_PANEL_ICON_SIZE_DP = 32;
    // The visible sidebar handle, not the touch window around it. The target display is 448 dpi
    // (density 2.8), so 80dp x 5dp reproduces the previous fixed 224x14 pixel pill.
    public static final int DEFAULT_PILL_HEIGHT_DP = 80;
    public static final int DEFAULT_PILL_THICKNESS_DP = 5;

    // Ranges are clamped in both directions so a bad Settings value cannot make the window
    // unusable or the gesture impossible to trigger.
    public static final int MIN_POINTERS = 2;
    public static final int MAX_POINTERS = 4;
    public static final int MIN_DISTANCE_DP = 40;
    public static final int MAX_DISTANCE_DP = 300;
    public static final int MIN_DURATION_MS = 200;
    public static final int MAX_DURATION_MS = 2000;
    public static final int MIN_WINDOW_PERCENT = 20;
    public static final int MAX_WINDOW_PERCENT = 100;
    public static final int MIN_PANEL_WIDTH_DP = 50;
    public static final int MAX_PANEL_WIDTH_DP = 120;
    public static final int MIN_PANEL_HEIGHT_DP = 120;
    public static final int MAX_PANEL_HEIGHT_DP = 500;
    public static final int MIN_PANEL_ICON_SIZE_DP = 24;
    public static final int MAX_PANEL_ICON_SIZE_DP = 64;
    public static final int MIN_PILL_HEIGHT_DP = 40;
    public static final int MAX_PILL_HEIGHT_DP = 200;
    public static final int MIN_PILL_THICKNESS_DP = 3;
    public static final int MAX_PILL_THICKNESS_DP = 16;

    private FreeformSettings() {}

    public static int getInt(Context context, String key, int defaultValue) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), key, defaultValue);
        } catch (Throwable error) {
            Log.w(TAG, "could not read " + key, error);
            return defaultValue;
        }
    }

    public static boolean isGestureEnabled(Context context) {
        return getInt(context, KEY_GESTURE_ENABLED,
                DEFAULT_GESTURE_ENABLED ? 1 : 0) != 0;
    }

    public static int gesturePointers(Context context) {
        return clamp(getInt(context, KEY_GESTURE_POINTERS, DEFAULT_GESTURE_POINTERS),
                MIN_POINTERS, MAX_POINTERS);
    }

    public static int gestureDistanceDp(Context context) {
        return clamp(getInt(context, KEY_GESTURE_DISTANCE_DP, DEFAULT_GESTURE_DISTANCE_DP),
                MIN_DISTANCE_DP, MAX_DISTANCE_DP);
    }

    public static int gestureDurationMs(Context context) {
        return clamp(getInt(context, KEY_GESTURE_DURATION_MS, DEFAULT_GESTURE_DURATION_MS),
                MIN_DURATION_MS, MAX_DURATION_MS);
    }

    public static int windowWidthPercent(Context context) {
        return clamp(getInt(context, KEY_WINDOW_WIDTH_PERCENT, DEFAULT_WINDOW_WIDTH_PERCENT),
                MIN_WINDOW_PERCENT, MAX_WINDOW_PERCENT);
    }

    public static int windowHeightPercent(Context context) {
        return clamp(getInt(context, KEY_WINDOW_HEIGHT_PERCENT, DEFAULT_WINDOW_HEIGHT_PERCENT),
                MIN_WINDOW_PERCENT, MAX_WINDOW_PERCENT);
    }

    public static int panelWidthDp(Context context) {
        return clamp(getInt(context, KEY_PANEL_WIDTH_DP, DEFAULT_PANEL_WIDTH_DP),
                MIN_PANEL_WIDTH_DP, MAX_PANEL_WIDTH_DP);
    }

    public static int panelHeightDp(Context context) {
        return clamp(getInt(context, KEY_PANEL_HEIGHT_DP, DEFAULT_PANEL_HEIGHT_DP),
                MIN_PANEL_HEIGHT_DP, MAX_PANEL_HEIGHT_DP);
    }

    public static int panelIconSizeDp(Context context) {
        return clamp(getInt(context, KEY_PANEL_ICON_SIZE_DP, DEFAULT_PANEL_ICON_SIZE_DP),
                MIN_PANEL_ICON_SIZE_DP, MAX_PANEL_ICON_SIZE_DP);
    }

    public static int pillHeightDp(Context context) {
        return clamp(getInt(context, KEY_PILL_HEIGHT_DP, DEFAULT_PILL_HEIGHT_DP),
                MIN_PILL_HEIGHT_DP, MAX_PILL_HEIGHT_DP);
    }

    public static int pillThicknessDp(Context context) {
        return clamp(getInt(context, KEY_PILL_THICKNESS_DP, DEFAULT_PILL_THICKNESS_DP),
                MIN_PILL_THICKNESS_DP, MAX_PILL_THICKNESS_DP);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
