package com.ys.freeform.server.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * Expands a snapshot of the floating window to full screen before its task is sent back to the
 * main display, so maximize reads as the window growing instead of the app vanishing and
 * reappearing. The snapshot keeps covering the screen while the reparented app produces its first
 * fullscreen frame, then fades away.
 */
class ExitAnimationOverlay internal constructor(
    private val window: FreeformWindow,
    private val overlay: FrameLayout,
    private val image: ImageView,
    private val bitmap: Bitmap,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val contentLeft: Int,
    private val contentTop: Int,
    private val contentWidth: Int,
    private val contentHeight: Int,
    /** The area the app really occupies once it is fullscreen (system bars excluded). */
    private val targetLeft: Int,
    private val targetTop: Int,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val onExpanded: () -> Unit,
) {
    private var animator: ValueAnimator? = null
    private var started = false
    private var released = false
    private var cancelled = false
    private var finishing = false

    /** True once the copy fills the screen and the task has been sent to the main display. */
    val isFinishing: Boolean get() = finishing

    private val timeout = Runnable {
        Log.w(TAG, "maximize animation timed out")
        if (!finishing) window.restoreFrameAfterMaximize()
        remove()
    }

    fun start(): Boolean {
        if (released) return false
        if (started) return true
        started = true

        // Hide the real frame while its copy is on screen. The copy covers exactly the same
        // pixels at the start, so the swap is invisible; the frame must not stay docked at its
        // floating size once the copy has grown past it.
        window.hideFrameForMaximize()

        val startScaleX = contentWidth.toFloat() / screenWidth
        val startScaleY = contentHeight.toFloat() / screenHeight
        val startTranslationX = contentLeft.toFloat()
        val startTranslationY = contentTop.toFloat()
        // Fill the app's real fullscreen area instead of the whole physical display. Expanding
        // under the status and navigation bars made the copy larger than the app, so it visibly
        // shrank back into the insets after the task had already moved.
        val endScaleX = targetWidth.toFloat() / screenWidth
        val endScaleY = targetHeight.toFloat() / screenHeight
        val endTranslationX = targetLeft.toFloat()
        val endTranslationY = targetTop.toFloat()
        image.pivotX = 0f
        image.pivotY = 0f
        image.scaleX = startScaleX
        image.scaleY = startScaleY
        image.translationX = startTranslationX
        image.translationY = startTranslationY

        image.postDelayed(timeout, TIMEOUT_MS)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = EXPAND_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                image.scaleX = startScaleX + (endScaleX - startScaleX) * fraction
                image.scaleY = startScaleY + (endScaleY - startScaleY) * fraction
                image.translationX = startTranslationX +
                        (endTranslationX - startTranslationX) * fraction
                image.translationY = startTranslationY +
                        (endTranslationY - startTranslationY) * fraction
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // cancel() also ends the animator; never start the task move after a cancel.
                    if (released || cancelled) return
                    finishing = true
                    onExpanded()
                }
            })
            start()
        }
        return true
    }

    /** The task is on the main display now; let the real fullscreen app show through. */
    fun reveal() {
        if (released) return
        image.animate()
            .alpha(0f)
            .setStartDelay(REVEAL_DELAY_MS)
            .setDuration(REVEAL_MS)
            .withEndAction { remove() }
            .start()
    }

    fun cancel() {
        if (released) return
        cancelled = true
        runCatching { animator?.cancel() }
        remove()
    }

    private fun remove() {
        if (released) return
        released = true
        runCatching { image.animate().cancel() }
        runCatching { image.removeCallbacks(timeout) }
        runCatching { window.windowManager.removeViewImmediate(overlay) }
            .onFailure { Log.w(TAG, "could not remove the maximize overlay", it) }
        runCatching { bitmap.recycle() }
    }

    private companion object {
        const val TAG = "YS-Freeform/ExitAnimation"
        // The copy grows over a little more than a third of a second: fast enough after a tap,
        // slow enough to read as the floating window filling the screen.
        const val EXPAND_MS = 360L
        // Give the reparented app a moment to draw its first fullscreen frame before revealing
        // it, then fade the copy out instead of cutting to it.
        const val REVEAL_DELAY_MS = 160L
        const val REVEAL_MS = 200L
        // Safety net for a view animation that never ends (for example the window was torn down
        // by something other than maximize). Never leave a fullscreen copy on top.
        const val TIMEOUT_MS = 2500L
    }
}

object FreeformExitAnimation {
    private const val TAG = "YS-Freeform/ExitAnimation"

    /**
     * Adds the expanding copy above everything. [bitmap] is owned by the returned overlay; it is
     * recycled when the overlay is removed, including when adding the window fails.
     */
    fun showOverlay(
        window: FreeformWindow,
        bitmap: Bitmap,
        contentLeft: Int,
        contentTop: Int,
        contentWidth: Int,
        contentHeight: Int,
        targetLeft: Int,
        targetTop: Int,
        targetWidth: Int,
        targetHeight: Int,
        onExpanded: () -> Unit,
    ): ExitAnimationOverlay? {
        val screenWidth = window.defaultDisplayWidth
        val screenHeight = window.defaultDisplayHeight
        if (screenWidth <= 0 || screenHeight <= 0 || contentWidth <= 0 || contentHeight <= 0 ||
            targetWidth <= 0 || targetHeight <= 0
        ) {
            bitmap.recycle()
            return null
        }
        val overlay = FrameLayout(window.context).apply {
            // The frame is hidden under the expanding copy; consume touches for the short
            // transition so taps cannot reach the invisible controls or the app behind the copy.
            setOnTouchListener { _, _ -> true }
        }
        val image = ImageView(window.context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
        }
        overlay.addView(
            image,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val params = WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            format = PixelFormat.RGBA_8888
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            gravity = Gravity.TOP or Gravity.LEFT
            windowAnimations = 0
            width = screenWidth
            height = screenHeight
            x = 0
            y = 0
            WindowFrameCompat.useFullDisplayFrame(this)
        }
        return runCatching {
            window.windowManager.addView(overlay, params)
            ExitAnimationOverlay(
                window, overlay, image, bitmap, screenWidth, screenHeight,
                contentLeft, contentTop, contentWidth, contentHeight,
                targetLeft, targetTop, targetWidth, targetHeight, onExpanded
            )
        }.onFailure {
            Log.w(TAG, "could not add the maximize overlay", it)
            bitmap.recycle()
        }.getOrNull()
    }
}
