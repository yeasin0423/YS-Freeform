package com.ys.sidebar.service

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import android.os.UserManager
import androidx.appcompat.content.res.AppCompatResources
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ys.sidebar.R
import com.ys.sidebar.bean.AppInfo
import com.ys.sidebar.room.DatabaseRepository
import com.ys.sidebar.room.SidebarAppsEntity
import com.ys.sidebar.utils.Logger
import com.ys.sidebar.utils.getBadgedIcon
import com.ys.sidebar.utils.getInfo
import com.ys.sidebar.utils.isResizeableActivity
import com.ys.sidebar.utils.isSidebarUserAllowed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * @author KindBrave
 * @since 2023/8/25
 */
class ServiceViewModel(private val application: Application): AndroidViewModel(application) {
    private val logger = Logger("ServiceViewModel")

    private val repository = DatabaseRepository(application)

    val sidebarAppListFlow: StateFlow<List<AppInfo>>
        get() = _sidebarAppList.asStateFlow()
    private val _sidebarAppList = MutableStateFlow<List<AppInfo>>(emptyList())

    private val appContext = application.applicationContext
    private val launcherApps = application.getSystemService(Context.LAUNCHER_APPS_SERVICE)!! as LauncherApps
    private val userManager = application.getSystemService(UserManager::class.java)!!
    private var callbacksRegistered = false

    val allAppActivity = AppInfo(
        "",
        AppCompatResources.getDrawable(appContext, R.drawable.ic_all)!!,
        ALL_APP_PACKAGE,
        ALL_APP_ACTIVITY,
        0
    )

    private val launcherAppsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) {
            logger.d("onPackageRemoved: $packageName")
            _sidebarAppList.value.getInfo(packageName, user)?.let {
                repository.deleteSidebarApp(it.packageName, it.activityName, it.userId)
            }
        }

        override fun onPackageAdded(packageName: String, user: UserHandle) {

        }

        override fun onPackageChanged(packageName: String, user: UserHandle) {
            logger.d("onPackageChanged: $packageName")
            val appInfo = application.packageManager.getApplicationInfo(packageName, 0)
            if (!appInfo.enabled) {
                onPackageRemoved(packageName, user)
            }
        }

        override fun onPackagesAvailable(
            packageNames: Array<out String>?,
            user: UserHandle?,
            replacing: Boolean
        ) {
            logger.d("onPackagesAvailable: ${packageNames.contentToString()}, $user")
        }

        override fun onPackagesUnavailable(
            packageNames: Array<out String>?,
            user: UserHandle?,
            replacing: Boolean
        ) {
            logger.d("onPackagesUnavailable: ${packageNames.contentToString()}, $user")
        }
    }

    private val userProfileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val user: UserHandle = intent.getParcelableExtra(Intent.EXTRA_USER, UserHandle::class.java) ?: return
            val userId = user.hashCode()
            logger.d("userProfileReceiver received ${intent.action} $user")
            when (intent.action) {
                PROFILE_AVAILABLE -> {
                    val sidebarApps = repository.getAllSidebarWithoutLiveData() ?: return
                    val newApps = sidebarApps
                        .filter { it.userId == userId }
                        .mapNotNull { entity ->
                            runCatching { entity.toAppInfo() }
                                .onFailure { e ->
                                    logger.e("failed to add entity $entity: $e" )
                                }
                                .getOrNull()
                        }
                    logger.d("userProfileReceiver added apps: $newApps")
                    // add them at the top
                    _sidebarAppList.value = newApps + _sidebarAppList.value
                }
                PROFILE_UNAVAILABLE -> {
                    _sidebarAppList.value = _sidebarAppList.value
                        .filter { it.userId != userId }
                }
            }
        }
    }

    companion object {
        private const val ALL_APP_PACKAGE = "com.ys.sidebar"
        private const val ALL_APP_ACTIVITY = "com.ys.sidebar.ui.all_app.AllAppActivity"
        const val PROFILE_AVAILABLE = "android.intent.action.PROFILE_AVAILABLE"
        const val PROFILE_UNAVAILABLE = "android.intent.action.PROFILE_UNAVAILABLE"
    }

    init {
        logger.d("init")
    }

    fun registerCallbacks() {
        if (callbacksRegistered) return
        logger.d("registerCallbacks")
        initSidebarAppList()
        launcherApps.registerCallback(launcherAppsCallback)
        registerUserProfileReceiver()
        callbacksRegistered = true
    }

    fun unregisterCallbacks() {
        if (!callbacksRegistered) return
        logger.d("unregisterCallbacks")
        launcherApps.unregisterCallback(launcherAppsCallback)
        appContext.unregisterReceiver(userProfileReceiver)
        viewModelScope.coroutineContext.cancelChildren()
        callbacksRegistered = false
    }

    fun destroy() {
        logger.d("destroy")
        runCatching { viewModelScope.cancel() }
    }

    private fun registerUserProfileReceiver() {
        appContext.registerReceiver(
            userProfileReceiver,
            IntentFilter().apply {
                addAction(PROFILE_AVAILABLE)
                addAction(PROFILE_UNAVAILABLE)
            },
            Context.RECEIVER_EXPORTED
        )
    }

    private fun initSidebarAppList() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.getAllSidebarAppsByFlow().collect { sidebarApps ->
                val apps = mutableListOf<AppInfo>()
                logger.d("initSidebarAppList: sidebarApps=$sidebarApps")
                sidebarApps?.forEach { entity ->
                    if (!userManager.isSidebarUserAllowed(entity.userId)) {
                        logger.w("initSidebarAppList: userid not allowed: $entity")
                        return@forEach
                    }
                    runCatching {
                        apps.add(entity.toAppInfo())
                    }.onFailure { e ->
                        logger.w("initSidebarAppList: removing $entity: $e")
                        repository.deleteSidebarApp(entity.packageName, entity.activityName, entity.userId)
                    }
                }
                logger.d("initSidebarAppList: apps=$apps")
                _sidebarAppList.value = apps
            }
        }
    }

    private fun SidebarAppsEntity.toAppInfo(): AppInfo {
        if (!application.isResizeableActivity(packageName, activityName)) {
            throw Exception("activity is not resizeable")
        }
        val info = application.packageManager.getApplicationInfo(
            packageName,
            PackageManager.GET_ACTIVITIES
        )
        if (!info.enabled) {
            throw Exception("package is disabled.")
        }
        return AppInfo(
            info.loadLabel(application.packageManager).toString(),
            application.getBadgedIcon(info, userId),
            packageName,
            activityName,
            userId
        )
    }
}
