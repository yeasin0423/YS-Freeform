package com.ys.sidebar.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * @author KindBrave
 * @since 2023/9/27
 */
class GestureListener(
    context: Context,
    private val callback: Callback
) : MGestureManager.MGestureListener {
    private var initialTouchX = 0.0f
    private var initialTouchY = 0.0f
    private var downX = 0.0f
    private var downY = 0.0f
    private var isLongPress = false
    private var opened = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressHandler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        isLongPress = true
        callback.beginMoveSideline()
    }

    companion object {
        private const val TAG = "GestureListener"
        private const val LONG_PRESS_MS = 500L
    }

    private fun openSidebar() {
        if (opened) return
        opened = true
        longPressHandler.removeCallbacks(longPressRunnable)
        callback.showSidebar()
    }

    override fun singleFingerSlipAction(
        gestureEvent: MGestureManager.GestureEvent?,
        startEvent: MotionEvent?,
        endEvent: MotionEvent?,
        velocity: Float
    ): Boolean {
        if (null != gestureEvent) {
            if (gestureEvent == MGestureManager.GestureEvent.SINGLE_GINGER_LEFT_SLIP || gestureEvent == MGestureManager.GestureEvent.SINGLE_GINGER_RIGHT_SLIP) {
                openSidebar()
            }
            return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                downX = event.rawX
                downY = event.rawY

                isLongPress = false
                opened = false
                longPressHandler.removeCallbacks(longPressRunnable)
                longPressHandler.postDelayed(longPressRunnable, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isLongPress) {
                    callback.moveSideline((event.rawX - initialTouchX).toInt(), (event.rawY - initialTouchY).toInt(), event.rawX.toInt(), event.rawY.toInt())
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                } else if (!opened) {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        openSidebar()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                longPressHandler.removeCallbacks(longPressRunnable)
                val isTap = event.actionMasked == MotionEvent.ACTION_UP && !isLongPress &&
                    !opened && abs(event.rawX - downX) <= touchSlop &&
                    abs(event.rawY - downY) <= touchSlop
                isLongPress = false
                callback.endMoveSideline()
                if (isTap) openSidebar()
                opened = false
            }
        }
    }

    interface Callback {
        fun showSidebar()
        fun beginMoveSideline()
        fun moveSideline(xChanged: Int, yChanged: Int, touchX: Int, touchY: Int)
        fun endMoveSideline()
    }
}
