package com.ys.sidebar.room

import android.content.Context
import com.ys.sidebar.room.MyDatabase.Companion.getDatabase
import kotlinx.coroutines.flow.Flow

/**
 * @author sunshine
 * @date 2021/1/31
 */
class DatabaseRepository(context: Context) {

    private val sidebarAppsDao: SidebarAppsDao

    fun insertSidebarApp(packageName: String, activityName: String, userId: Int) {
        try {
            sidebarAppsDao.insert(packageName, activityName, userId)
        } catch (_: Exception) {
        }
    }

    fun deleteSidebarApp(packageName: String, activityName: String, userId: Int) {
        sidebarAppsDao.delete(packageName, activityName, userId)
    }

    fun getAllSidebarAppsByFlow(): Flow<List<SidebarAppsEntity>?> {
        return sidebarAppsDao.getAllByFlow()
    }

    fun getAllSidebarWithoutLiveData() : List<SidebarAppsEntity>? {
        return sidebarAppsDao.getAllWithoutLiveData()
    }

    init {
        val database = getDatabase(context)
        sidebarAppsDao = database.sidebarAppsDao
    }
}
