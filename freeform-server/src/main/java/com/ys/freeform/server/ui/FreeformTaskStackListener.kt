package com.ys.freeform.server.ui

import android.app.ActivityManager
import android.app.ITaskStackListener
import android.content.ComponentName
import android.view.Display
import android.window.TaskSnapshot
import com.ys.freeform.server.util.Debug.dlog
import kotlin.math.max
import kotlin.math.min

class FreeformTaskStackListener(
    private val displayId: Int,
    private val window: FreeformWindow
) : ITaskStackListener.Stub() {

    var taskId = -1

    // These callbacks are dispatched from the activity manager inside system_server, so a
    // reflective failure must not escape and kill the process.
    private fun displayIdOf(taskInfo: ActivityManager.RunningTaskInfo): Int =
        runCatching { taskInfo.javaClass.getField("displayId").get(taskInfo) as Int }
            .getOrElse {
                dlog(TAG, "cannot read displayId from $taskInfo: $it")
                Display.INVALID_DISPLAY
            }

    companion object {
        private const val TAG = "YS-Freeform/FreeformTaskStackListener"

        const val PORTRAIT = 1
        const val LANDSCAPE_1 = 0
        const val LANDSCAPE_2 = 6
    }

    override fun onTaskStackChanged() {

    }

    override fun onActivityPinned(packageName: String, userId: Int, taskId: Int, stackId: Int) {

    }

    override fun onActivityUnpinned() {

    }

    override fun onActivityRestartAttempt(
        task: ActivityManager.RunningTaskInfo?,
        homeTaskVisible: Boolean,
        clearedTask: Boolean,
        wasVisible: Boolean
    ) {

    }

    override fun onActivityForcedResizable(packageName: String, taskId: Int, reason: Int) {

    }

    override fun onActivityDismissingDockedTask() {

    }

    override fun onActivityLaunchOnSecondaryDisplayFailed(
        taskInfo: ActivityManager.RunningTaskInfo?,
        requestedDisplayId: Int
    ) {

    }

    override fun onActivityLaunchOnSecondaryDisplayRerouted(
        taskInfo: ActivityManager.RunningTaskInfo?,
        requestedDisplayId: Int
    ) {

    }

    override fun onTaskCreated(taskId: Int, componentName: ComponentName?) {

    }

    override fun onTaskRemoved(taskId: Int) {
        if (this.taskId == taskId) {
            dlog(TAG, "onTaskRemoved $taskId")
            window.postOnHandler { 
                destroy("onTaskRemoved", shouldRemoveTask = true)
            }
        }
    }

    override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo?) {
        val info = taskInfo ?: return
        val displayId = displayIdOf(info)
        if (this.displayId == displayId) {
            // TODO: move to android.provider.Settings
            // if (FreeformWindowManager.settings.showImeInFreeform) {
            //     SystemServiceHolder.windowManager.setDisplayImePolicy(displayId, 0)
            // }
            taskId = info.taskId
            dlog(TAG, "onTaskMovedToFront $taskId")
        }
    }

    override fun onTaskDescriptionChanged(taskInfo: ActivityManager.RunningTaskInfo?) {
        val info = taskInfo ?: return
        val displayId = displayIdOf(info)
        if (this.displayId == displayId) {
            taskId = info.taskId
            dlog(TAG, "onTaskDescriptionChanged $info")
        }
    }

    override fun onActivityRequestedOrientationChanged(taskId: Int, requestedOrientation: Int) {

    }

    override fun onTaskRemovalStarted(taskInfo: ActivityManager.RunningTaskInfo?) {
        val info = taskInfo ?: return
        val displayId = displayIdOf(info)
        if (this.displayId == displayId) {
            taskId = info.taskId
            dlog(TAG, "onTaskRemovalStarted $taskId")
            // window.removeView()
        }
    }

    override fun onTaskProfileLocked(taskInfo: ActivityManager.RunningTaskInfo, userId: Int) {

    }

    override fun onTaskSnapshotChanged(taskId: Int, snapshot: TaskSnapshot) {

    }

    override fun onBackPressedOnTaskRoot(taskInfo: ActivityManager.RunningTaskInfo?) {

    }

    override fun onTaskDisplayChanged(taskId: Int, newDisplayId: Int) {
        if (taskId == this.taskId && newDisplayId == Display.DEFAULT_DISPLAY) {
            window.postOnHandler {
                destroy(
                    "onTaskDisplayChanged: $taskId to main display",
                    delayDisplayRelease = true,
                )
            }
        } else if (newDisplayId == displayId) {
            this.taskId = taskId
            dlog(TAG, "onTaskDisplayChanged: $taskId to freeform display")
        }
    }

    override fun onRecentTaskListUpdated() {

    }

    override fun onRecentTaskListFrozenChanged(frozen: Boolean) {

    }

    override fun onRecentTaskRemovedForAddTask(taskId: Int) {

    }

    override fun onTaskFocusChanged(taskId: Int, focused: Boolean) {

    }

    override fun onTaskRequestedOrientationChanged(taskId: Int, requestedOrientation: Int) {
        if (taskId == this.taskId) {
            dlog(TAG, "onTaskRequestedOrientationChanged: $requestedOrientation")
            window.postOnHandler {
                val longest = max(freeformConfig.width, freeformConfig.height)
                val shortest = min(freeformConfig.width, freeformConfig.height)
                when (requestedOrientation) {
                    PORTRAIT -> {
                        dlog(TAG, "PORTRAIT")
                        freeformConfig.width = shortest
                        freeformConfig.height = longest
                    }
                    LANDSCAPE_1, LANDSCAPE_2 -> {
                        dlog(TAG, "LANDSCAPE")
                        freeformConfig.width = longest
                        freeformConfig.height = shortest
                    }
                }
                // Recompute the miniature from the new aspect ratio instead of just swapping it.
                updateHangUpSize()
                changeOrientation()
                // The host window just changed shape. Resize the virtual display to the same
                // aspect ratio, otherwise the TextureView stretches the old frame into the new
                // window (and the mini preview is distorted too).
                measureScale()
                resizeFreeformDisplay()
            }
        }
    }

    override fun onActivityRotation(displayId: Int) {

    }

    override fun onTaskMovedToBack(taskInfo: ActivityManager.RunningTaskInfo?) {

    }

    override fun onLockTaskModeChanged(mode: Int) {

    }

    override fun onTaskSnapshotInvalidated(taskId: Int) {

    }
}
