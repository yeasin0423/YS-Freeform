package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Context.CONTEXT_IGNORE_SECURITY
import android.content.Context.CONTEXT_INCLUDE_CODE
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup

@SuppressLint("WrongConstant", "DiscouragedApi")
class RemoteResourceHolder(context: Context, private val resPkg: String) {

    private lateinit var remoteContext: Context

    companion object {
        private const val TAG = "YS-Freeform/RemoteResourceHolder"
    }

    init {
        try {
            remoteContext = context.createPackageContext(resPkg, CONTEXT_INCLUDE_CODE or CONTEXT_IGNORE_SECURITY)
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "init", e)
            runCatching { remoteContext = context.createPackageContext(resPkg, CONTEXT_INCLUDE_CODE or CONTEXT_IGNORE_SECURITY) }
        }
    }

    fun getLayout(layoutName: String): ViewGroup? {
        return try {
            val freeformLayoutId = remoteContext.resources.getIdentifier(layoutName, "layout", resPkg)
                val r = LayoutInflater.from(remoteContext).inflate(freeformLayoutId, null, false)
            if (null == r) Log.e(TAG, "can not find layout $layoutName")
            r as ViewGroup
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "getLayout", e)
            null
        }
    }

    /**
     * Resolves a dimension from the freeform app's resources. The system-server context that owns
     * this window cannot see them, so they must be looked up in the remote package.
     */
    fun getDimension(name: String): Int {
        return try {
            val id = remoteContext.resources.getIdentifier(name, "dimen", resPkg)
            if (id > 0) remoteContext.resources.getDimensionPixelSize(id) else 0
        } catch (e: Exception) {
            Log.e(TAG, "getDimension($name)", e)
            0
        }
    }

    fun <T : View> getLayoutChildViewByTag(layout: ViewGroup, tagName: String): T? {
        return try {
            val r = layout.findViewWithTag<T>(tagName)
            if (null == r) Log.e(TAG, "can not find tag $tagName in $layout")
            r
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "getLayoutChildViewByTag", e)
            null
        }
    }
}
