package com.ys.freeform

import android.app.Application

class YSFreeform: Application() {

    override fun onCreate() {
        super.onCreate()
        YSFreeformServiceManager.init()
    }

    companion object {
        private const val TAG = "YS-Freeform"
        const val CONFIG = "config"
    }
}
