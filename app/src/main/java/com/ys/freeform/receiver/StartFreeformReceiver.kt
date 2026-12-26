package com.ys.freeform.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Binder
import com.ys.freeform.YSFreeform
import com.ys.freeform.YSFreeformServiceManager
import com.ys.freeform.utils.Debug
import com.ys.freeform.utils.Logger
import kotlin.math.roundToInt

/**
 * @author KindBrave
 * @since 2023/9/19
 */
class StartFreeformReceiver : BroadcastReceiver() {
    private val logger = Logger(TAG)
    companion object {
        private const val TAG = "StartFreeformReceiver"
        private const val ACTION = "com.ys.freeform.START_FREEFORM"
        private const val PREPARE_ACTION = "com.ys.freeform.PREPARE_SYSTEM_OVERLAY"
        private const val SIDEBAR_GESTURE_ACTION = "com.ys.freeform.SET_SIDEBAR_GESTURE"
    }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION &&
            intent.action != PREPARE_ACTION &&
            intent.action != SIDEBAR_GESTURE_ACTION
        ) return

        val senderUid = Binder.getCallingUid()
        val senderPackages = context.packageManager.getPackagesForUid(senderUid)
        if (senderPackages == null || senderPackages.none {
                it == "com.ys.freeform" || it == "com.ys.sidebar"
            }) {
            logger.e("Rejecting freeform request from untrusted uid=$senderUid")
            return
        }

        if (intent.action == PREPARE_ACTION) {
            YSFreeformServiceManager.prepareSystemOverlay()
            return
        }

        if (intent.action == SIDEBAR_GESTURE_ACTION) {
            YSFreeformServiceManager.setSidebarGestureRegion(
                intent.getIntExtra("side", 0),
                intent.getIntExtra("left", 0),
                intent.getIntExtra("top", 0),
                intent.getIntExtra("right", 0),
                intent.getIntExtra("bottom", 0),
            )
            return
        }

        if (Debug.isDebug) logger.d("onReceive ${intent.extras}")
        val packageName = intent.getStringExtra("packageName")
        val activityName = intent.getStringExtra("activityName")
        val userId = intent.getIntExtra("userId", 0)
        val taskId = intent.getIntExtra("taskId", -1)

        if (packageName != null && activityName != null) {
            val sp = context.getSharedPreferences(YSFreeform.CONFIG, Context.MODE_PRIVATE)
            val screenWidth = context.resources.displayMetrics.widthPixels
            val screenHeight = context.resources.displayMetrics.heightPixels
            val screenDensityDpi = context.resources.displayMetrics.densityDpi
            YSFreeformServiceManager.createWindow(
                packageName,
                activityName,
                userId,
                taskId,
                sp.getInt("freeform_width", (screenWidth * 0.7f).roundToInt()),
                sp.getInt("freeform_height", (screenHeight * 0.4f).roundToInt()),
                sp.getInt("freeform_dpi", screenDensityDpi),
            )
        }
    }
}
