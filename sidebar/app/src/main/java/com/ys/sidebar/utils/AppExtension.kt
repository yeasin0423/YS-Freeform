package com.ys.sidebar.utils

import android.app.Application
import android.app.prediction.AppTarget
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle
import android.util.Log
import com.ys.sidebar.bean.SidebarAppInfo

/**
 * Stable identity of an app entry, used to match entries between the pinned
 * list, the app suggestions and the settings app list.
 */
fun appKey(packageName: String, activityName: String, userId: Int): String =
    "$userId/$packageName/$activityName"

fun SidebarAppInfo.toKey(): String = appKey(packageName, activityName, userId)

fun AppTarget.toAppKey(): String? = className?.let { className ->
    appKey(packageName, className, user.hashCode())
}

fun Application.isResizeableActivity(component: ComponentName): Boolean {
    return runCatching {
        val info = packageManager.getActivityInfo(component, /* flags */ 0)
        val resizeMode = info.javaClass.getField("resizeMode").getInt(info)
        resizeMode != ActivityInfo.RESIZE_MODE_UNRESIZEABLE
    }.onFailure {
        Log.e(MAIN_TAG, "failed to get activity info for $component: $it")
    }.getOrDefault(false)
}

fun Application.isResizeableActivity(packageName: String, activityName: String): Boolean =
    isResizeableActivity(ComponentName(packageName, activityName))

fun Application.getBadgedIcon(appInfo: ApplicationInfo, userHandle: UserHandle): Drawable =
    packageManager.getUserBadgedIcon(
        appInfo.loadIcon(packageManager),
        userHandle
    )

fun Application.getBadgedIcon(appInfo: ApplicationInfo, userId: Int): Drawable =
    getBadgedIcon(appInfo, Process.myUserHandle())
