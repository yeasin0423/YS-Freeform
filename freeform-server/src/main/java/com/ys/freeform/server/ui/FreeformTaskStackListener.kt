package com.ys.freeform.server.ui

import android.app.ActivityManager
import android.app.ITaskStackListener
import android.content.ComponentName
import android.view.Display
import android.window.TaskSnapshot
import com.ys.freeform.server.ActivityRelaunchGuard
import com.ys.freeform.server.util.Debug.dlog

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

    /**
     * The system refused a launch that was aimed at the freeform display, so the floating frame
     * never gets an app in it. Close the empty frame and open the app on the main display instead:
     * without the fallback the tap would silently do nothing and leave a black window behind.
     */
    override fun onActivityLaunchOnSecondaryDisplayFailed(
        taskInfo: ActivityManager.RunningTaskInfo?,
        requestedDisplayId: Int
    ) {
        if (requestedDisplayId != displayId) return
        dlog(TAG, "launch on freeform display $displayId failed: $taskInfo")
        window.postOnHandler {
            onFreeformLaunchRejected(
                "launch on freeform display failed",
                openOnMainDisplay = true
            )
        }
    }

    /**
     * The system already moved the launch to the main display, so the app is visible fullscreen
     * and the floating frame is empty. Tear the frame down without launching a second copy.
     */
    override fun onActivityLaunchOnSecondaryDisplayRerouted(
        taskInfo: ActivityManager.RunningTaskInfo?,
        requestedDisplayId: Int
    ) {
        if (requestedDisplayId != displayId) return
        dlog(TAG, "launch on freeform display $displayId rerouted: $taskInfo")
        window.postOnHandler {
            onFreeformLaunchRejected(
                "launch rerouted to the main display",
                openOnMainDisplay = false
            )
        }
    }

    override fun onTaskCreated(taskId: Int, componentName: ComponentName?) {

    }

    override fun onTaskRemoved(taskId: Int) {
        if (this.taskId == taskId) {
            dlog(TAG, "onTaskRemoved $taskId")
            // The display must outlive the task until this callback; the window then releases it.
            window.postOnHandler {
                this.onTaskRemoved(taskId)
            }
        }
    }

    override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo?) {
        val info = taskInfo ?: return
        val displayId = displayIdOf(info)
        if (this.displayId == displayId) {
            // Covers apps launched straight onto the freeform display: mark the display-move
            // configuration changes as handled now so maximizing them back to the default display
            // does not relaunch them.
            ActivityRelaunchGuard.markDisplayMoveHandled(info.taskId)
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
            // Also covers apps launched directly on the freeform display before the task was
            // moved to the front, so maximizing later keeps the same activity instance.
            ActivityRelaunchGuard.markDisplayMoveHandled(taskId)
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
                // A shape change invalidates the end rect of a running minimize/restore
                // transition; land it first so the window is never resized while the copy flies.
                cancelWindowMorph(finish = true)
                when (requestedOrientation) {
                    PORTRAIT -> {
                        dlog(TAG, "PORTRAIT")
                        applyNaturalSize(portrait = true)
                    }
                    LANDSCAPE_1, LANDSCAPE_2 -> {
                        dlog(TAG, "LANDSCAPE")
                        applyNaturalSize(portrait = false)
                    }
                }
                // A fixed-size window cannot always take the app's requested shape: fit it to the
                // screen before resizing the host window.
                fitFreeformWindowToScreen()
                // Recompute the miniature from the new aspect ratio instead of just swapping it.
                updateHangUpSize()
                changeOrientation()
                scheduleSafeAreaUpdate()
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
