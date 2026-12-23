package com.ys.freeform.server.ui

import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.util.Log

object FreeformAnimation {
    private const val TAG = "YS-Freeform/FreeformAnimation"

    fun moveInScreenAnimator(start: Int, end: Int, dur: Long, moveX: Boolean, window: FreeformWindow) {
        AnimatorSet().apply {
            play(
                ValueAnimator.ofInt(start, end).apply {
                    addUpdateListener {
                        // Animator callbacks run on the window's looper inside system_server;
                        // a failed update must not take the process down.
                        runCatching {
                            window.windowManager.updateViewLayout(
                                window.freeformLayout,
                                window.windowParams.apply {
                                    if (moveX) x = it.animatedValue as Int
                                    else y = it.animatedValue as Int
                                }
                            )
                        }.onFailure { Log.e(TAG, "moveInScreen update failed", it) }
                    }
                }
            )
            duration = dur
            start()
        }
    }

}
