package com.ys.sidebar.ui.sidebar

import android.content.ContentResolver
import android.provider.Settings
import android.util.Log

/**
 * Settings shared with the freeform server. They live in [Settings.Global] because the gesture
 * detector and the window sizing run inside system_server: writing them with the sidebar's
 * WRITE_SECURE_SETTINGS permission (granted at boot by service.sh) lets system_server read them
 * directly, without a binder link that would have to survive reboots.
 *
 * Keep the keys and defaults in sync with
 * `freeform-server/src/main/java/com/ys/freeform/server/FreeformSettings.java`.
 */
data class FreeformSettings(
    val gestureEnabled: Boolean = DEFAULT_GESTURE_ENABLED,
    val gesturePointers: Int = DEFAULT_GESTURE_POINTERS,
    val gestureDistanceDp: Int = DEFAULT_GESTURE_DISTANCE_DP,
    val gestureDurationMs: Int = DEFAULT_GESTURE_DURATION_MS,
    val windowWidthPercent: Int = DEFAULT_WINDOW_WIDTH_PERCENT,
    val windowHeightPercent: Int = DEFAULT_WINDOW_HEIGHT_PERCENT,
    val panelWidthDp: Int = DEFAULT_PANEL_WIDTH_DP,
    val panelHeightDp: Int = DEFAULT_PANEL_HEIGHT_DP,
    val panelIconSizeDp: Int = DEFAULT_PANEL_ICON_SIZE_DP,
    val pillHeightDp: Int = DEFAULT_PILL_HEIGHT_DP,
    val pillThicknessDp: Int = DEFAULT_PILL_THICKNESS_DP,
) {
    companion object {
        private const val TAG = "YS-Sidebar/FreeformSettings"

        const val KEY_GESTURE_ENABLED = "ys_freeform_gesture_enabled"
        const val KEY_GESTURE_POINTERS = "ys_freeform_gesture_pointers"
        const val KEY_GESTURE_DISTANCE_DP = "ys_freeform_gesture_distance_dp"
        const val KEY_GESTURE_DURATION_MS = "ys_freeform_gesture_duration_ms"
        const val KEY_WINDOW_WIDTH_PERCENT = "ys_freeform_window_width_percent"
        const val KEY_WINDOW_HEIGHT_PERCENT = "ys_freeform_window_height_percent"
        const val KEY_PANEL_WIDTH_DP = "ys_freeform_panel_width_dp"
        const val KEY_PANEL_HEIGHT_DP = "ys_freeform_panel_height_dp"
        const val KEY_PANEL_ICON_SIZE_DP = "ys_freeform_panel_icon_size_dp"
        const val KEY_PILL_HEIGHT_DP = "ys_freeform_pill_height_dp"
        const val KEY_PILL_THICKNESS_DP = "ys_freeform_pill_thickness_dp"

        const val DEFAULT_GESTURE_ENABLED = true
        const val DEFAULT_GESTURE_POINTERS = 3
        const val DEFAULT_GESTURE_DISTANCE_DP = 120
        const val DEFAULT_GESTURE_DURATION_MS = 700
        const val DEFAULT_WINDOW_WIDTH_PERCENT = 60
        const val DEFAULT_WINDOW_HEIGHT_PERCENT = 53
        const val DEFAULT_PANEL_WIDTH_DP = 60
        const val DEFAULT_PANEL_HEIGHT_DP = 150
        const val DEFAULT_PANEL_ICON_SIZE_DP = 32
        // The target display is 448 dpi (density 2.8): 80dp x 5dp is the old 224x14 pixel pill.
        const val DEFAULT_PILL_HEIGHT_DP = 80
        const val DEFAULT_PILL_THICKNESS_DP = 5

        /** Range the server clamps the same values to, so the page never shows an unusable value. */
        val POINTER_RANGE = 2..4
        val DISTANCE_RANGE = 40..300
        val DURATION_RANGE = 200..2000
        val WIDTH_RANGE = 30..100
        val HEIGHT_RANGE = 20..95
        val PANEL_WIDTH_RANGE = 50..120
        val PANEL_HEIGHT_RANGE = 120..500
        val PANEL_ICON_SIZE_RANGE = 24..64
        val PILL_HEIGHT_RANGE = 40..200
        val PILL_THICKNESS_RANGE = 3..16

        fun read(resolver: ContentResolver): FreeformSettings = FreeformSettings(
            gestureEnabled = getInt(
                resolver, KEY_GESTURE_ENABLED, if (DEFAULT_GESTURE_ENABLED) 1 else 0
            ) != 0,
            gesturePointers = getInt(
                resolver, KEY_GESTURE_POINTERS, DEFAULT_GESTURE_POINTERS
            ).coerceIn(POINTER_RANGE),
            gestureDistanceDp = getInt(
                resolver, KEY_GESTURE_DISTANCE_DP, DEFAULT_GESTURE_DISTANCE_DP
            ).coerceIn(DISTANCE_RANGE),
            gestureDurationMs = getInt(
                resolver, KEY_GESTURE_DURATION_MS, DEFAULT_GESTURE_DURATION_MS
            ).coerceIn(DURATION_RANGE),
            windowWidthPercent = getInt(
                resolver, KEY_WINDOW_WIDTH_PERCENT, DEFAULT_WINDOW_WIDTH_PERCENT
            ).coerceIn(WIDTH_RANGE),
            windowHeightPercent = getInt(
                resolver, KEY_WINDOW_HEIGHT_PERCENT, DEFAULT_WINDOW_HEIGHT_PERCENT
            ).coerceIn(HEIGHT_RANGE),
            panelWidthDp = getInt(
                resolver, KEY_PANEL_WIDTH_DP, DEFAULT_PANEL_WIDTH_DP
            ).coerceIn(PANEL_WIDTH_RANGE),
            panelHeightDp = getInt(
                resolver, KEY_PANEL_HEIGHT_DP, DEFAULT_PANEL_HEIGHT_DP
            ).coerceIn(PANEL_HEIGHT_RANGE),
            panelIconSizeDp = getInt(
                resolver, KEY_PANEL_ICON_SIZE_DP, DEFAULT_PANEL_ICON_SIZE_DP
            ).coerceIn(PANEL_ICON_SIZE_RANGE),
            pillHeightDp = getInt(
                resolver, KEY_PILL_HEIGHT_DP, DEFAULT_PILL_HEIGHT_DP
            ).coerceIn(PILL_HEIGHT_RANGE),
            pillThicknessDp = getInt(
                resolver, KEY_PILL_THICKNESS_DP, DEFAULT_PILL_THICKNESS_DP
            ).coerceIn(PILL_THICKNESS_RANGE),
        )

        fun write(resolver: ContentResolver, settings: FreeformSettings) {
            runCatching {
                Settings.Global.putInt(
                    resolver, KEY_GESTURE_ENABLED, if (settings.gestureEnabled) 1 else 0
                )
                Settings.Global.putInt(
                    resolver, KEY_GESTURE_POINTERS,
                    settings.gesturePointers.coerceIn(POINTER_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_GESTURE_DISTANCE_DP,
                    settings.gestureDistanceDp.coerceIn(DISTANCE_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_GESTURE_DURATION_MS,
                    settings.gestureDurationMs.coerceIn(DURATION_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_WINDOW_WIDTH_PERCENT,
                    settings.windowWidthPercent.coerceIn(WIDTH_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_WINDOW_HEIGHT_PERCENT,
                    settings.windowHeightPercent.coerceIn(HEIGHT_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_PANEL_WIDTH_DP,
                    settings.panelWidthDp.coerceIn(PANEL_WIDTH_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_PANEL_HEIGHT_DP,
                    settings.panelHeightDp.coerceIn(PANEL_HEIGHT_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_PANEL_ICON_SIZE_DP,
                    settings.panelIconSizeDp.coerceIn(PANEL_ICON_SIZE_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_PILL_HEIGHT_DP,
                    settings.pillHeightDp.coerceIn(PILL_HEIGHT_RANGE)
                )
                Settings.Global.putInt(
                    resolver, KEY_PILL_THICKNESS_DP,
                    settings.pillThicknessDp.coerceIn(PILL_THICKNESS_RANGE)
                )
            }.onFailure {
                Log.e(TAG, "could not persist freeform settings", it)
            }
        }

        private fun getInt(resolver: ContentResolver, key: String, fallback: Int): Int =
            runCatching { Settings.Global.getInt(resolver, key, fallback) }
                .onFailure { Log.w(TAG, "could not read $key", it) }
                .getOrDefault(fallback)
    }
}
