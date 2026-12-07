package com.ys.sidebar.utils

import android.os.Process
import android.os.UserManager
import com.ys.sidebar.bean.SidebarUserInfo

fun UserManager.getSidebarFilteredUsers(): List<SidebarUserInfo> {
    val myUserId = Process.myUserHandle().hashCode()
    return getUserProfiles().map { handle ->
        val userId = handle.hashCode()
        SidebarUserInfo(
            userId,
            handle,
            if (userId != myUserId) " ($userId)" else ""
        )
    }
}

fun UserManager.isSidebarUserAllowed(userId: Int): Boolean =
    userId == Process.myUserHandle().hashCode()
