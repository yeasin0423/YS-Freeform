package com.ys.freeform.server.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.ys.freeform.server.SystemServiceHolder
import com.ys.freeform.server.util.Debug.slog
import kotlin.math.exp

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
    private val onFinished: (EntryAnimationOverlay) -> Unit,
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

        // Keep the floating frame transparent until the cross-fade starts. The snapshot already
        // covers the window while it shrinks, and hiding the live frame stops a mid-morph
        // orientation resize from showing around the snapshot's edges.
        val windowFrame = window.freeformLayout
        windowFrame.alpha = 0f
        // Scale about the screen center, then move that (now smaller) center onto the app area.
        // Scaling about the frame center instead would keep the wrong part of the snapshot
        // fixed and drift the copy away from the window.
        val screenCenterX = screenWidth / 2f
        val screenCenterY = screenHeight / 2f
        image.pivotX = screenCenterX
        image.pivotY = screenCenterY
        val positionInterpolator = PathInterpolator(0.25f, 0.0f, 0.2f, 1.0f)

        // One linear animator drives both transforms: the position uses the eased interpolator
        // below, while alpha uses the raw time fraction so the copy stays opaque for most of the
        // morph and fades only over the final frames.
        var smoothedScaleX = 1f
        var smoothedScaleY = 1f
        var smoothedTranslationX = 0f
        var smoothedTranslationY = 0f
        var targetInitialized = false
        var lastTargetWidth = 0
        var lastTargetHeight = 0
        var lastTargetLeft = 0
        var lastTargetTop = 0
        var lastFrameAt = 0L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { valueAnimator ->
                val timeFraction = valueAnimator.animatedValue as Float
                val fraction = positionInterpolator.getInterpolation(timeFraction)
                // Re-read the frame every frame. An app that requests the other orientation while
                // its task is being moved resizes the host window during the morph; freezing the
                // target here made the copy land on the stale bounds, which read as a blink just
                // as the window buttons appeared.
                root.getLocationOnScreen(location)
                val frameWidth = root.width
                val frameHeight = root.height
                val frameLeft = location[0]
                val frameTop = location[1]
                // Interpolate each axis onto the content rect instead of shrinking the copy by a
                // single "fit inside" factor. The window and the screen have different aspect
                // ratios, so a uniform factor left the copy narrower than the content at the end:
                // the live app and the control strips showed through the gap while the copy was
                // still opaque, which read as a reload. Landing exactly on the content rect also
                // keeps the controls covered until the very last frame.
                val endScaleX = if (frameWidth > 0) frameWidth.toFloat() / screenWidth else 1f
                val endScaleY = if (frameHeight > 0) frameHeight.toFloat() / screenHeight else 1f
                val endTranslationX = frameLeft + frameWidth / 2f - screenCenterX
                val endTranslationY = frameTop + frameHeight / 2f - screenCenterY

                val now = SystemClock.uptimeMillis()
                val dtMs = if (lastFrameAt == 0L) 0f else
                    (now - lastFrameAt).coerceIn(0L, 64L).toFloat()
                lastFrameAt = now
                if (!targetInitialized) {
                    smoothedScaleX = endScaleX
                    smoothedScaleY = endScaleY
                    smoothedTranslationX = endTranslationX
                    smoothedTranslationY = endTranslationY
                    targetInitialized = true
                } else {
                    if (frameWidth != lastTargetWidth || frameHeight != lastTargetHeight ||
                        frameLeft != lastTargetLeft || frameTop != lastTargetTop
                    ) {
                        slog(
                            TAG,
                            "entry morph retarget t=${SystemClock.uptimeMillis()}" +
                                " rect=($frameLeft,$frameTop ${frameWidth}x$frameHeight)"
                        )
                    }
                    // A layout or orientation change can move the target while the copy is in
                    // flight. Ease the target over a few frames instead of jumping the whole
                    // copy to the new bounds in one frame; during the final fade snap tighter so
                    // the copy still lands exactly on the live window.
                    val tauMs = if (timeFraction > ALPHA_HOLD_FRACTION) {
                        FADE_TARGET_SMOOTHING_MS
                    } else {
                        TARGET_SMOOTHING_MS
                    }
                    val blend = if (dtMs > 0f) 1f - exp(-dtMs / tauMs) else 0f
                    smoothedScaleX += (endScaleX - smoothedScaleX) * blend
                    smoothedScaleY += (endScaleY - smoothedScaleY) * blend
                    smoothedTranslationX += (endTranslationX - smoothedTranslationX) * blend
                    smoothedTranslationY += (endTranslationY - smoothedTranslationY) * blend
                }
                lastTargetWidth = frameWidth
                lastTargetHeight = frameHeight
                lastTargetLeft = frameLeft
                lastTargetTop = frameTop

                image.scaleX = 1f + (smoothedScaleX - 1f) * fraction
                image.scaleY = 1f + (smoothedScaleY - 1f) * fraction
                image.translationX = smoothedTranslationX * fraction
                image.translationY = smoothedTranslationY * fraction
                // Fade according to linear time, not the eased progress. The eased value reaches
                // ALPHA_HOLD_FRACTION early, which stretched the cross-fade over almost half the
                // morph and showed the reflowed live window through the snapshot; fading over the
                // last ~80ms keeps the copy opaque until it is nearly on the floating frame.
                image.alpha = if (timeFraction <= ALPHA_HOLD_FRACTION) 1f
                    else 1f - (timeFraction - ALPHA_HOLD_FRACTION) /
                            (1f - ALPHA_HOLD_FRACTION)
                if (timeFraction >= ALPHA_HOLD_FRACTION) windowFrame.alpha = 1f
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
        // Reveal the floating frame before taking the covering copy away in case the animation
        // was cancelled or ran at a zero animator scale before its fade began.
        window.freeformLayout.alpha = 1f
        runCatching { window.windowManager.removeViewImmediate(overlay) }
            .onFailure { Log.w(TAG, "could not remove the entry overlay", it) }
        snapshot.release()
        onFinished(this)
    }

    private companion object {
        const val TAG = "YS-Freeform/EntryAnimation"
        // Long enough to read as the app shrinking instead of a cut, but shorter than the previous
        // 720ms that felt sluggish on device. The window reveal and the first rendered frame stay
        // separated: the snapshot starts moving only once the floating window has settled, so this
        // is the full visible morph time.
        const val DURATION_MS = 600L
        // Keep the copy opaque almost to the end, then fade over the final ~14% of the time. A long
        // cross-fade showed the freshly reflowed app under the stale snapshot, which looked like
        // the app reloading right before the window buttons appeared.
        const val ALPHA_HOLD_FRACTION = 0.86f
        // Time constant for easing target changes (size/location) while the copy is in flight.
        const val TARGET_SMOOTHING_MS = 55f
        // Shorter time constant during the final fade so the copy lands on the live bounds.
        const val FADE_TARGET_SMOOTHING_MS = 12f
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
    fun showOverlay(
        window: FreeformWindow,
        snapshot: EntrySnapshot,
        onFinished: (EntryAnimationOverlay) -> Unit,
    ): EntryAnimationOverlay? {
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
            EntryAnimationOverlay(
                window, snapshot, overlay, image, screenWidth, screenHeight, onFinished
            )
        }.onFailure {
            Log.w(TAG, "could not add the entry overlay", it)
            snapshot.release()
        }.getOrNull()
    }
}
