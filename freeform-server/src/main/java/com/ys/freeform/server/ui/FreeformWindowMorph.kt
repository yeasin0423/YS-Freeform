package com.ys.freeform.server.ui

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView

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
    private val end: Rect,
    private val iconMode: MorphIconMode,
) {
    private var released = false

    /** Alpha of the whole copy; faded out while the live window fades back in. */
    var alpha: Float
        get() = overlay.alpha
        set(value) {
            overlay.alpha = value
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

    /**
     * Adds the snapshot copy above everything. It starts at [start] and animates onto [end]; the
     * caller owns the returned overlay and must remove it. [bitmap] is recycled with the overlay.
     */
    fun showOverlay(
        window: FreeformWindow,
        bitmap: Bitmap,
        start: Rect,
        end: Rect,
        iconMode: MorphIconMode,
        iconDrawable: Drawable?,
        iconPaddingPx: Int,
    ): WindowMorphOverlay? {
        val screenWidth = window.defaultDisplayWidth
        val screenHeight = window.defaultDisplayHeight
        if (screenWidth <= 0 || screenHeight <= 0 || start.width() <= 0 || start.height() <= 0 ||
            end.width() <= 0 || end.height() <= 0
        ) {
            bitmap.recycle()
            return null
        }
        val overlay = FrameLayout(window.context)
        val content = ImageView(window.context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
            // Anchored top left; the scale and translation map it onto the current bounds.
            pivotX = 0f
            pivotY = 0f
        }
        overlay.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val icon = if (iconDrawable != null && iconMode != MorphIconMode.NONE) {
            val rect = if (iconMode == MorphIconMode.ICON_AT_END) end else start
            ImageView(window.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(iconDrawable)
                setPadding(iconPaddingPx, iconPaddingPx, iconPaddingPx, iconPaddingPx)
                alpha = if (iconMode == MorphIconMode.ICON_AT_END) 0f else 1f
            }.also { iconView ->
                overlay.addView(
                    iconView,
                    FrameLayout.LayoutParams(rect.width(), rect.height()).apply {
                        leftMargin = rect.left
                        topMargin = rect.top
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
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            gravity = Gravity.TOP or Gravity.LEFT
            windowAnimations = 0
            width = screenWidth
            height = screenHeight
            x = 0
            y = 0
        }
        return runCatching {
            window.windowManager.addView(overlay, params)
            WindowMorphOverlay(
                window.windowManager, overlay, content, icon, bitmap,
                screenWidth, screenHeight, start, end, iconMode
            ).also { it.setProgress(0f) }
        }.onFailure {
            Log.w(TAG, "could not add the morph overlay", it)
            bitmap.recycle()
        }.getOrNull()
    }
}
