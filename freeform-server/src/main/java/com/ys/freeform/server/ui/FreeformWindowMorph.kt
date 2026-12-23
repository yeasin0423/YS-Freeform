package com.ys.freeform.server.ui

import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.ys.freeform.server.util.dpToPx
import kotlin.math.min

/** Which end of a window morph shows the app icon instead of the live app content. */
enum class MorphIconMode {
    NONE,

    /** Shrinking to the floating icon: the icon crossfades in as the copy lands. */
    ICON_AT_END,

    /** Growing from the floating icon: the icon crossfades out while the content appears. */
    ICON_AT_START,
}

/**
 * A snapshot copy of the floating window used for the minimize, iconify and restore transitions.
 *
 * The copy lives in its own full-screen window and is moved with view transforms only, while the
 * real window is hidden and switched to its final bounds in one step. Animating the real window's
 * bounds moved and resized its surface every frame, so the system had to scale the previous
 * frame's buffer into the new bounds; that is what read on device as the window shaking.
 */
class WindowMorphOverlay internal constructor(
    private val windowManager: WindowManager,
    private val overlay: FrameLayout,
    private val content: ImageView,
    private val icon: ImageView?,
    private val bitmap: Bitmap,
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val start: Rect,
    private var end: Rect,
    private val iconMode: MorphIconMode,
) {
    private var released = false

    /** The rect the copy sits on at progress 0. */
    val startRect: Rect get() = start

    /** The rect the copy lands on; valid once [setEndRect] has been called. */
    val targetRect: Rect get() = Rect(end)

    /** Alpha of the whole copy; faded out while the live window fades back in. */
    var alpha: Float
        get() = overlay.alpha
        set(value) {
            overlay.alpha = value
        }

    /**
     * Sets the rect the copy animates onto. The window state is applied after the copy has already
     * been added (so the window is never uncovered while it is hidden and resized), so the end is
     * only known then.
     */
    fun setEndRect(rect: Rect) {
        if (released) return
        end = rect
        if (iconMode != MorphIconMode.ICON_AT_END) return
        val iconView = icon ?: return
        iconView.layoutParams = (iconView.layoutParams as FrameLayout.LayoutParams).apply {
            width = rect.width()
            height = rect.height()
            leftMargin = rect.left
            topMargin = rect.top
        }
    }

    /** Places the copy on the start to end line. */
    fun setProgress(fraction: Float) {
        if (released) return
        val left = start.left + (end.left - start.left) * fraction
        val top = start.top + (end.top - start.top) * fraction
        val width = start.width() + (end.width() - start.width()) * fraction
        val height = start.height() + (end.height() - start.height()) * fraction
        content.scaleX = width / screenWidth
        content.scaleY = height / screenHeight
        content.translationX = left
        content.translationY = top
        // Keep the frame's corner radius constant on screen instead of scaling the outline with
        // the copy, which made the rounded corners grow and shrink during the transition.
        content.invalidateOutline()
        val iconAlpha = when (iconMode) {
            MorphIconMode.NONE -> 0f
            MorphIconMode.ICON_AT_END ->
                ((fraction - ICON_CROSSFADE_START) / (1f - ICON_CROSSFADE_START)).coerceIn(0f, 1f)
            MorphIconMode.ICON_AT_START ->
                (1f - fraction / ICON_CROSSFADE_LENGTH).coerceIn(0f, 1f)
        }
        icon?.alpha = iconAlpha
        content.alpha = if (iconMode == MorphIconMode.NONE) 1f else 1f - iconAlpha
    }

    /**
     * Runs [action] once the copy has drawn its first frame, on the window's handler thread.
     *
     * A freshly added overlay window has no buffer until it has drawn once. Hiding the real window
     * before that leaves its area blank for a frame, which reads as the window flickering at the
     * start of every transition. The copy shows the same pixels as the window, so waiting for its
     * first frame is invisible.
     */
    fun whenFirstFrameDrawn(action: () -> Unit) {
        if (released) return
        val viewTreeObserver = overlay.viewTreeObserver
        if (!viewTreeObserver.isAlive) {
            overlay.post { action() }
            return
        }
        viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (overlay.viewTreeObserver.isAlive) {
                    overlay.viewTreeObserver.removeOnPreDrawListener(this)
                }
                // The frame is submitted during this traversal, and the render thread queues it
                // asynchronously. Wait one more display frame before hiding the real window, so
                // the copy's first buffer is already on screen when the window disappears.
                overlay.post {
                    overlay.postOnAnimation {
                        if (!released) action()
                    }
                }
                return true
            }
        })
    }

    fun remove() {
        if (released) return
        released = true
        runCatching { windowManager.removeViewImmediate(overlay) }
            .onFailure { Log.w(TAG, "could not remove the morph overlay", it) }
        runCatching { bitmap.recycle() }
    }

    private companion object {
        const val TAG = "YS-Freeform/WindowMorph"
        // The app icon only replaces the content near the end of the shrink (and near the start
        // of the grow). Crossfading over the whole animation showed the icon stretched by the
        // non-square window shape.
        const val ICON_CROSSFADE_START = 0.65f
        const val ICON_CROSSFADE_LENGTH = 0.3f
    }
}

object FreeformWindowMorph {
    private const val TAG = "YS-Freeform/WindowMorph"
    // Matches the 12dp corner radius of freeform_content_bg in the app resources.
    private const val MORPH_CORNER_RADIUS_DP = 12f

    /**
     * Adds the snapshot copy above everything, sitting exactly on [start]. The copy is added
     * before the real window is hidden, so the smaller of the two always covers the same pixels;
     * [WindowMorphOverlay.setEndRect] is called once the window's target bounds are known. The
     * caller owns the returned overlay and must remove it. [bitmap] is recycled with the overlay.
     */
    fun showOverlay(
        window: FreeformWindow,
        bitmap: Bitmap,
        start: Rect,
        iconMode: MorphIconMode,
        iconDrawable: Drawable?,
        iconPaddingPx: Int,
    ): WindowMorphOverlay? {
        val screenWidth = window.defaultDisplayWidth
        val screenHeight = window.defaultDisplayHeight
        if (screenWidth <= 0 || screenHeight <= 0 || start.width() <= 0 || start.height() <= 0) {
            bitmap.recycle()
            return null
        }
        val overlay = FrameLayout(window.context).apply {
            // The copy covers the window while it is hidden and moved; consume touches for the
            // short transition so they cannot reach the hidden window underneath or trigger a
            // second action before the new state is on screen.
            setOnTouchListener { _, _ -> true }
        }
        val cornerRadius = MORPH_CORNER_RADIUS_DP.dpToPx(window.context)
        val content = ImageView(window.context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
            // Anchored top left; the scale and translation map it onto the current bounds.
            pivotX = 0f
            pivotY = 0f
            // The live content is clipped to the floating frame's rounded outline. Clipping the
            // copy the same way keeps the four corners from flipping between square and rounded
            // as the copy takes over and hands the window back.
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    // The outline is in the view's local (unscaled) coordinates, so compensate
                    // for the transform to keep the radius the same number of screen pixels.
                    val scale = ((view.scaleX + view.scaleY) * 0.5f).coerceAtLeast(0.01f)
                    val radius = min(cornerRadius / scale, min(view.width, view.height) / 2f)
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
        overlay.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val icon = if (iconDrawable != null && iconMode != MorphIconMode.NONE) {
            // The end rect is unknown until the window target state is applied; start at the copy
            // and reposition when the end is set.
            ImageView(window.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(iconDrawable)
                setPadding(iconPaddingPx, iconPaddingPx, iconPaddingPx, iconPaddingPx)
                alpha = if (iconMode == MorphIconMode.ICON_AT_END) 0f else 1f
            }.also { iconView ->
                overlay.addView(
                    iconView,
                    FrameLayout.LayoutParams(start.width(), start.height()).apply {
                        leftMargin = start.left
                        topMargin = start.top
                    }
                )
            }
        } else {
            null
        }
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
            WindowMorphOverlay(
                window.windowManager, overlay, content, icon, bitmap,
                screenWidth, screenHeight, start, Rect(start), iconMode
            ).also { it.setProgress(0f) }
        }.onFailure {
            Log.w(TAG, "could not add the morph overlay", it)
            bitmap.recycle()
        }.getOrNull()
    }
}
