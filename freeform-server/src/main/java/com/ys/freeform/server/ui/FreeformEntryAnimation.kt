package com.ys.freeform.server.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.ys.freeform.server.SystemServiceHolder

/** A hardware-backed copy of a task snapshot that must be released after it stops being drawn. */
class EntrySnapshot(val bitmap: Bitmap, private val buffer: HardwareBuffer?) {
    fun release() {
        runCatching { buffer?.close() }
    }
}

/**
 * A full-screen copy of the app placed above the floating window. It shrinks onto the floating
 * frame and fades out, so moving a task into freeform reads as the app itself shrinking instead
 * of disappearing and reappearing in a smaller window.
 */
class EntryAnimationOverlay internal constructor(
    private val window: FreeformWindow,
    private val snapshot: EntrySnapshot,
    private val overlay: FrameLayout,
    private val image: ImageView,
    private val screenWidth: Int,
    private val screenHeight: Int,
) {
    private var started = false
    private var released = false
    private var animator: ValueAnimator? = null
    private val location = IntArray(2)

    /** Idempotent: call it on every rendered frame until the window has a size to animate to. */
    fun start(): Boolean {
        if (released) return false
        if (started) return true
        val root = window.freeformRootView
        if (root.width <= 0 || root.height <= 0) return false
        started = true

        // The floating frame is hidden until the snapshot is ready to shrink onto it; at this
        // point the snapshot still covers the whole screen, so revealing the frame is invisible.
        window.freeformLayout.alpha = 1f
        // Scale about the screen center, then move that (now smaller) center onto the app area.
        // Scaling about the frame center instead would keep the wrong part of the snapshot
        // fixed and drift the copy away from the window.
        val screenCenterX = screenWidth / 2f
        val screenCenterY = screenHeight / 2f
        image.pivotX = screenCenterX
        image.pivotY = screenCenterY

        // One animator drives scale and alpha so the copy stays opaque for most of the morph:
        // fading early would show the still-small window through it before the app has reflowed.
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            // A gentler curve than the old 1.6 so the longer duration is spread across the whole
            // morph instead of finishing most of the shrink in the first few frames.
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                // Re-read the frame every frame. An app that requests the other orientation while
                // its task is being moved resizes the host window during the morph; freezing the
                // target here made the copy land on the stale bounds, which read as a blink just
                // as the window buttons appeared.
                root.getLocationOnScreen(location)
                val frameWidth = root.width
                val frameHeight = root.height
                // Interpolate each axis onto the content rect instead of shrinking the copy by a
                // single "fit inside" factor. The window and the screen have different aspect
                // ratios, so a uniform factor left the copy narrower than the content at the end:
                // the live app and the control strips showed through the gap while the copy was
                // still opaque, which read as a reload. Landing exactly on the content rect also
                // keeps the controls covered until the very last frame.
                val endScaleX = if (frameWidth > 0) frameWidth.toFloat() / screenWidth else 1f
                val endScaleY = if (frameHeight > 0) frameHeight.toFloat() / screenHeight else 1f
                val frameCenterX = location[0] + frameWidth / 2f
                val frameCenterY = location[1] + frameHeight / 2f
                val endTranslationX = frameCenterX - screenCenterX
                val endTranslationY = frameCenterY - screenCenterY
                image.scaleX = 1f + (endScaleX - 1f) * fraction
                image.scaleY = 1f + (endScaleY - 1f) * fraction
                image.translationX = endTranslationX * fraction
                image.translationY = endTranslationY * fraction
                image.alpha = if (fraction <= ALPHA_HOLD_FRACTION) 1f
                    else 1f - (fraction - ALPHA_HOLD_FRACTION) / (1f - ALPHA_HOLD_FRACTION)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = remove()
            })
            start()
        }
        return true
    }

    fun cancel() {
        runCatching { animator?.cancel() }
        remove()
    }

    private fun remove() {
        if (released) return
        released = true
        runCatching { window.windowManager.removeViewImmediate(overlay) }
            .onFailure { Log.w(TAG, "could not remove the entry overlay", it) }
        snapshot.release()
    }

    private companion object {
        const val TAG = "YS-Freeform/EntryAnimation"
        // Long enough to read as the app shrinking instead of a cut, but the previous 900ms felt
        // sluggish on device. The window reveal and the first rendered frame stay separated: the
        // snapshot starts moving only once the floating window has settled, so this is the full
        // visible morph time.
        const val DURATION_MS = 720L
        // Keep the copy opaque almost to the end, then fade over the last few frames. A long
        // cross-fade showed the freshly reflowed app under the stale snapshot, which looked like
        // the app reloading right before the window buttons appeared.
        const val ALPHA_HOLD_FRACTION = 0.85f
    }
}

object FreeformEntryAnimation {
    private const val TAG = "YS-Freeform/EntryAnimation"

    /**
     * Reads the app's fullscreen snapshot before its task is moved. A hardware bitmap is used so
     * the full-screen copy costs no software copy; [EntrySnapshot.release] closes the buffer when
     * the animation ends.
     */
    fun captureTaskSnapshot(taskId: Int): EntrySnapshot? {
        if (taskId < 0) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching { captureApi29(taskId) }
            .onFailure { Log.w(TAG, "could not capture the task snapshot", it) }
            .getOrNull()
    }

    @android.annotation.SuppressLint("NewApi")
    private fun captureApi29(taskId: Int): EntrySnapshot? {
        val taskManager = SystemServiceHolder.activityTaskManager ?: return null
        // Prefer a real, current snapshot over the cached one, which can be from the last time the
        // app was backgrounded. Both methods are hidden framework calls, so tolerate either one
        // being unavailable on an OEM build.
        val snapshot = runCatching { taskManager.takeTaskSnapshot(taskId, false) }.getOrNull()
            ?: runCatching { taskManager.getTaskSnapshot(taskId, false) }.getOrNull()
            ?: return null
        val buffer = snapshot.hardwareBuffer ?: return null
        val bitmap = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
        if (bitmap == null) {
            runCatching { buffer.close() }
            return null
        }
        return EntrySnapshot(bitmap, buffer)
    }

    /**
     * Adds the full-screen snapshot window. Call this before the task is moved to the freeform
     * display so the app is still covered while the transition runs.
     */
    fun showOverlay(window: FreeformWindow, snapshot: EntrySnapshot): EntryAnimationOverlay? {
        val context = window.context
        val screenWidth = window.defaultDisplayWidth
        val screenHeight = window.defaultDisplayHeight
        if (screenWidth <= 0 || screenHeight <= 0) {
            snapshot.release()
            return null
        }
        val overlay = FrameLayout(context).apply {
            // The fullscreen copy covers the app while its task is being moved; consume touches
            // for the short transition so a tap cannot reach the app being reparented or the
            // floating controls underneath the copy.
            setOnTouchListener { _, _ -> true }
        }
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(snapshot.bitmap)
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
            EntryAnimationOverlay(window, snapshot, overlay, image, screenWidth, screenHeight)
        }.onFailure {
            Log.w(TAG, "could not add the entry overlay", it)
            snapshot.release()
        }.getOrNull()
    }
}
