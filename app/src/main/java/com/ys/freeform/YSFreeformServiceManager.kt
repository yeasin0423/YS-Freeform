package com.ys.freeform

import android.app.PendingIntent
import android.os.ServiceManager
import android.util.Log
import com.ys.freeform.IYSFreeformUIService
import java.util.Date

object YSFreeformServiceManager {
    private const val TAG = "YSFreeformServiceManager"
    private var iYSFreeformService: IYSFreeformUIService? = null

    fun init() {
        try {
            val r = ServiceManager.getService("ys_freeform")
            iYSFreeformService = IYSFreeformUIService.Stub.asInterface(r)
            iYSFreeformService?.ping()
        } catch (e: Exception) {
            Log.e(TAG, "$e")
            e.printStackTrace()
        }
    }

    fun ping(): Boolean {
        return try {
            iYSFreeformService!!.ping()
            true
        } catch (e: Exception) {
            Log.e(TAG, "$e")
            e.printStackTrace()
            false
        }
    }

    fun createWindow(packageName: String, activityName: String, userId: Int, taskId: Int,
            width: Int, height: Int, densityDpi: Int) {
        iYSFreeformService?.startAppInFreeform(
            packageName,
            activityName,
            userId,
            taskId,
            null,
            width,
            height,
            densityDpi
        )
    }

    fun createWindow(pendingIntent: PendingIntent?, width: Int, height: Int, densityDpi: Int) {
        iYSFreeformService?.startAppInFreeform(
            pendingIntent?.creatorPackage?:"pendingIntentCreatorPackage",
            "unknownActivity-${Date().time}",
            -100,
            -1,
            pendingIntent,
            width,
            height,
            densityDpi
        )
    }

    fun removeFreeform(freeformId: String) {
        iYSFreeformService?.removeFreeform(freeformId)
    }

    fun prepareSystemOverlay() {
        if (iYSFreeformService == null) init()
        // The bundled APKs always match the module, but a partly updated install must not crash
        // the receiver when the service predates the method.
        runCatching { iYSFreeformService?.prepareSystemOverlay() }
            .onFailure { Log.w(TAG, "prepareSystemOverlay failed", it) }
    }

    fun setSidebarGestureRegion(side: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (iYSFreeformService == null) init()
        runCatching {
            iYSFreeformService?.setSidebarGestureRegion(side, left, top, right, bottom)
        }.onFailure { Log.w(TAG, "setSidebarGestureRegion failed", it) }
    }
}
