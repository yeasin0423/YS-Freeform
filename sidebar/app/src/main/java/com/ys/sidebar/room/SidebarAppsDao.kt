package com.ys.sidebar.room

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * @author sunshine
 * @date 2021/1/31
 */
@Dao
interface SidebarAppsDao {

    @Query("INSERT INTO SidebarAppsEntity(packageName, activityName, userId) VALUES(:packageName, :activityName, :userId)")
    fun insert(packageName: String, activityName: String, userId: Int)

    @Query("DELETE FROM SidebarAppsEntity WHERE packageName = :packageName and activityName = :activityName and userId = :userId")
    fun delete(packageName: String, activityName: String, userId: Int)

    @Query("SELECT * FROM SidebarAppsEntity")
    fun getAllByFlow() : Flow<List<SidebarAppsEntity>?>

    @Query("SELECT * FROM SidebarAppsEntity")
    fun getAllWithoutLiveData() : List<SidebarAppsEntity>?
}
