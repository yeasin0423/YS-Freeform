package com.ys.sidebar.utils

import android.os.UserHandle
import com.ys.sidebar.bean.AppInfo

/**
 * @author KindBrave
 * @since 2023/8/29
 */
fun List<AppInfo>.getInfo(packageName: String, userHandle: UserHandle): AppInfo? {
    for (item in this) {
        if (
            item.packageName == packageName &&
            item.userId == userHandle.hashCode()) return item
    }
    return null
}
