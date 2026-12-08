package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.ys.freeform.server.YSFreeformServiceHolder
import com.ys.freeform.server.SystemServiceHolder
import kotlin.math.max
import kotlin.math.roundToInt

private const val TOUCH_TAG = "YS-Freeform/TouchListener"

class MoveTouchListener(
    private val window: FreeformWindow
) : View.OnTouchListener{
    private var startX = 0.0f
    private var startY = 0.0f
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        // Touch listeners are invoked from the system handler, so failures must be contained.
        runCatching {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    window.windowManager.updateViewLayout(window.freeformLayout, window.windowParams.apply {
                        x = (x + event.rawX - startX).roundToInt()
                        y = (y + event.rawY - startY).roundToInt()
                    })
                    startX = event.rawX
                    startY = event.rawY
                }
                MotionEvent.ACTION_UP -> {
                    window.makeSureFreeformInScreen()
                }
            }
        }.onFailure { Log.e(TOUCH_TAG, "move touch failed", it) }
        return true
    }
}

class LeftViewClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        window.close()
    }

}

/**
 * to full screen
 */
class LeftViewLongClickListener(private val window: FreeformWindow): View.OnLongClickListener {
    companion object {
        private const val TAG = "YS-Freeform/TouchListener"
    }
    override fun onLongClick(v: View): Boolean {
        if (null != window.freeformTaskStackListener) {
            val taskId = window.freeformTaskStackListener!!.taskId
            if (taskId == -1) {
                Log.e(TAG, "taskId is -1, cannot move")
                return true
            }
            window.postOnWorkerHandler {
                runCatching { SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(taskId, Display.DEFAULT_DISPLAY) }
                    .onFailure { Log.e(TAG, "moveRootTaskToDisplay failed: $it") }
            }
        }
        // not required because taskStackListener's onTaskDisplayChanged() will be called
        // which in turn calls destroy()
        // window.destroy("MaximizeButtonClickListener")
        return true
    }
}

/**
 * change orientation
 */
class RightViewLongClickListener(private val window: FreeformWindow): View.OnLongClickListener {
    override fun onLongClick(v: View): Boolean {
        window.postOnHandler {
            // hangup
            handleHangUp()
        }
        return true
    }
}

class RightViewClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        YSFreeformServiceHolder.back(window.displayId)
    }
}

class ScaleTouchListener(private val window: FreeformWindow, private val isRight: Boolean = true): View.OnTouchListener {
    private var startX = 0.0f
    private var startY = 0.0f
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        runCatching {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    window.freeformRootView.layoutParams = window.freeformRootView.layoutParams.apply {
                        val xDelta = if (isRight) (event.rawX - startX) else (startX - event.rawX)
                        val yDelta = event.rawY - startY
                        width = max(25, (window.freeformRootView.width + xDelta).roundToInt())
                        height = max(25, (window.freeformRootView.height + yDelta).roundToInt())
                        if (width > height) {
                            if (xDelta < 0) width = height
                            else height = width
                        }
                    }
                    startX = event.rawX
                    startY = event.rawY
                }
                MotionEvent.ACTION_UP -> {
                    if (window.freeformView.surfaceTexture != null) {
                        window.freeformConfig.width = window.freeformRootView.layoutParams.width
                        window.freeformConfig.height = window.freeformRootView.layoutParams.height
                        window.postOnHandler { makeSureFreeformInScreen() }
                        window.measureScale()
                        window.updateHangUpSize()
                        window.resizeFreeformDisplay()
                    }
                }
            }
        }.onFailure { Log.e(TOUCH_TAG, "scale touch failed", it) }
        return true
    }
}

/**
 * Drives the live miniature window: tap restores it, dragging moves it around the screen.
 */
class HangUpGestureListener(private val window: FreeformWindow) : GestureDetector.SimpleOnGestureListener() {
    private var startX = 0
    private var startY = 0
    private var startRawX = 0f
    private var startRawY = 0f

    override fun onDown(e: MotionEvent): Boolean {
        startX = window.windowParams.x
        startY = window.windowParams.y
        startRawX = e.rawX
        startRawY = e.rawY
        return true
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        window.postOnHandler { handleHangUp() }
        return true
    }

    override fun onScroll(
        e1: MotionEvent?,
        e2: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {
        if (e1 == null) return true
        // Track from the down position, not from the previous event, so the miniature follows
        // the finger instead of jumping towards its origin on every move.
        val x = (startX + e2.rawX - startRawX).roundToInt()
        val y = (startY + e2.rawY - startRawY).roundToInt()
        window.postOnHandler { moveHangUpTo(x, y) }
        return true
    }
}
