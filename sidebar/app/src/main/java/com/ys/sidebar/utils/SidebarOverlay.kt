package com.ys.sidebar.utils

import android.content.Context
import android.content.Intent
import android.view.WindowManagerHidden.LayoutParams

/**
 * Shared wiring for the sidebar's overlay windows.
 *
 * Settings (and a few other system screens) hides every non-system overlay while it is visible.
 * {@code SYSTEM_APPLICATION_OVERLAY} is a signature permission, so the sidebar cannot request it
 * directly. The Zygisk system-server module has the permission and exempts the sidebar's window
 * sessions; the window only needs to carry the matching private flag.
 */
object SidebarOverlay {
    private const val FREEFORM_PACKAGE = "com.ys.freeform"
    private const val ACTION_PREPARE = "com.ys.freeform.PREPARE_SYSTEM_OVERLAY"

    /** Marks an overlay window as a system application overlay. */
    fun applySystemFlag(params: LayoutParams) {
        params.privateFlags = params.privateFlags or
                LayoutParams.PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY
    }

    /**
     * Asks the system server to mark this app's window sessions as allowed to create system
     * application overlays, and to unhide windows that Settings has already hidden.
     */
    fun notifySystemPrepared(context: Context) {
        val intent = Intent(ACTION_PREPARE).apply {
            setPackage(FREEFORM_PACKAGE)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        }
        context.sendBroadcast(intent)
    }
}
