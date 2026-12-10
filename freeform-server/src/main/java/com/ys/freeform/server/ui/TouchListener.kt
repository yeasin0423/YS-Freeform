package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.ys.freeform.server.YSFreeformServiceHolder
import com.ys.freeform.server.SystemServiceHolder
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

class CloseClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        window.close()
    }
}

/**
 * Moves the task to the main display; the task stack listener then tears down this window.
 */
class MaximizeClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        if (null != window.freeformTaskStackListener) {
            val taskId = window.freeformTaskStackListener!!.taskId
            if (taskId == -1) {
                Log.e(TOUCH_TAG, "taskId is -1, cannot maximize")
                return
            }
            window.postOnWorkerHandler {
                runCatching {
                    SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(
                        taskId, Display.DEFAULT_DISPLAY
                    )
                }.onFailure { Log.e(TOUCH_TAG, "moveRootTaskToDisplay failed: $it") }
            }
        }
    }
}

/**
 * Shrinks the window to the live miniature.
 */
class MinimizeClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        window.postOnHandler { handleHangUp() }
    }
}

/**
 * Shrinks the window down to a floating app icon.
 */
class IconifyClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        window.postOnHandler { handleIconify() }
    }
}

class BackClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        YSFreeformServiceHolder.back(window.displayId)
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

/**
 * Drives the floating app icon: tap restores the window, dragging moves the badge.
 */
class IconifiedGestureListener(private val window: FreeformWindow) : GestureDetector.SimpleOnGestureListener() {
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
        window.postOnHandler { handleIconify() }
        return true
    }

    override fun onScroll(
        e1: MotionEvent?,
        e2: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {
        if (e1 == null) return true
        val x = (startX + e2.rawX - startRawX).roundToInt()
        val y = (startY + e2.rawY - startRawY).roundToInt()
        window.postOnHandler { moveIconTo(x, y) }
        return true
    }
}
