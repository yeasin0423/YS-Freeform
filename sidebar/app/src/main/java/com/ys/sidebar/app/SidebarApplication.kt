package com.ys.sidebar.app

import android.app.Application
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * @author KindBrave
 * @since 2023/9/25
 */
class SidebarApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // The sidebar uses platform services that are hidden from the public SDK.
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("L")
        }.onFailure {
            Log.w("YS-Sidebar", "Could not install hidden API exemptions", it)
        }
    }

    companion object {
        const val CONFIG = "config"
    }
}
