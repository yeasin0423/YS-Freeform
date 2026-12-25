package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.ys.freeform.server.YSFreeformServiceHolder
import kotlin.math.roundToInt

private const val TOUCH_TAG = "YS-Freeform/TouchListener"

class MoveTouchListener(
    private val window: FreeformWindow
) : View.OnTouchListener{
    private var startX = 0.0f
    private var startY = 0.0f
    // Track the unrounded window position so sub-pixel movement from each touch event
    // accumulates instead of being truncated away (which made the window lag behind the finger).
    private var positionX = 0.0f
    private var positionY = 0.0f
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        // Touch listeners are invoked from the system handler, so failures must be contained.
        runCatching {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    window.onUserMoveStarted()
                    startX = event.rawX
                    startY = event.rawY
                    positionX = window.windowParams.x.toFloat()
                    positionY = window.windowParams.y.toFloat()
                }
                MotionEvent.ACTION_MOVE -> {
                    positionX += event.rawX - startX
                    positionY += event.rawY - startY
                    startX = event.rawX
                    startY = event.rawY
                    val x = positionX.roundToInt()
                    val y = positionY.roundToInt()
                    window.windowManager.updateViewLayout(window.freeformLayout, window.windowParams.apply {
                        this.x = x
                        this.y = y
                    })
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    window.makeSureFreeformInScreen()
                    window.onUserMoveFinished()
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
 * Expands the window to fullscreen with a short animation; the task stack listener then tears
 * down this window once the app is back on the main display.
 */
class MaximizeClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        window.maximizeToFullscreen()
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
