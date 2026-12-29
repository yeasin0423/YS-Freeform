package com.ys.sidebar.service

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManagerHidden.LayoutParams
import android.view.animation.DecelerateInterpolator
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.ys.sidebar.app.SidebarApplication
import com.ys.sidebar.bean.AppInfo
import com.ys.sidebar.ui.sidebar.FreeformSettings
import com.ys.sidebar.ui.theme.SidebarTheme
import com.ys.sidebar.utils.Logger
import com.ys.sidebar.utils.SidebarOverlay
import kotlin.math.roundToInt

/**
 * @author KindBrave
 * @since 2023/9/26
 */
class SidebarView(
    private val context: Context,
    private val viewModel: ServiceViewModel,
    private val callback: Callback
) : SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle get() = lifecycleRegistry

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private val composeView: View
    private var sidebarPositionX = 0
    private var sidebarPositionY = 0
    private var isShowing = false
    private var isClosing = false
    private val panelWidthDpState = mutableStateOf(FreeformSettings.DEFAULT_PANEL_WIDTH_DP)
    private val panelIconSizeDpState = mutableStateOf(FreeformSettings.DEFAULT_PANEL_ICON_SIZE_DP)
    private var disposed = false
    private var slideAnimator: ValueAnimator? = null
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val layoutParams = LayoutParams()
    private val logger = Logger(TAG)
    private val handler = Handler(Looper.getMainLooper())

    private val sharedPrefs by lazy {
        context.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)
    }

    companion object {
        private const val PANEL_ANIMATION_MS = 300L
        private const val PACKAGE = "com.ys.freeform"
        private const val ACTION = "com.ys.freeform.START_FREEFORM"
        private const val TAG = "SidebarView"
    }

    init {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        composeView = object : AbstractComposeView(context) {
            private val backCallback = OnBackInvokedCallback { removeView() }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    backCallback
                )
            }

            override fun onDetachedFromWindow() {
                findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(backCallback)
                super.onDetachedFromWindow()
            }

            @Composable
            override fun Content() {
                SidebarTheme {
                    SidebarComposeView(
                        viewModel = viewModel,
                        launchApp = { launchAppInFreeform(it) },
                        dockRight = sidebarPositionX >= 0,
                        panelWidthDp = panelWidthDpState.value,
                        panelIconSizeDp = panelIconSizeDpState.value,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }.apply {
            setViewTreeLifecycleOwner(this@SidebarView)
            setViewTreeSavedStateRegistryOwner(this@SidebarView)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
    }

    private fun launchAppInFreeform(appInfo: AppInfo) {
        val intent = Intent(ACTION).apply {
            setPackage(PACKAGE)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            putExtra("packageName", appInfo.packageName)
            putExtra("activityName", appInfo.activityName)
            putExtra("userId", appInfo.userId)
        }
        context.sendBroadcast(intent)
        removeView()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showView() {
        if (isShowing || isClosing) return

        layoutParams.apply {
            type = LayoutParams.TYPE_APPLICATION_OVERLAY
            // Keep the panel touch-modal while open so a touch outside it is consumed by this
            // window rather than passed through to the app behind it. The touch listener below
            // dismisses the panel on that first outside touch without activating the underlying
            // control.
            flags = LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    LayoutParams.FLAG_HARDWARE_ACCELERATED
            format = PixelFormat.RGBA_8888
            // The panel slides in by moving its whole window. A system window animation would
            // run at the same time and briefly show the panel at the wrong edge/position.
            windowAnimations = 0
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            SidebarOverlay.applySystemFlag(this)
        }

        updateSidebarPosition()
        isShowing = true

        composeView.translationX = 0f
        composeView.setOnTouchListener { view, event ->
            if (isClosing) {
                true
            } else if (event.actionMasked == MotionEvent.ACTION_OUTSIDE ||
                (event.actionMasked == MotionEvent.ACTION_DOWN && isOutside(view, event))
            ) {
                removeView()
                true
            } else {
                false
            }
        }

        handler.post {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) // this also emits ON_START
            runCatching {
                val targetX = layoutParams.x
                // Start the panel one panel-width beyond the docked edge, then slide the window
                // itself into place. Translating the child view only clips it inside the
                // already-positioned window, which made the right-side panel look like it came
                // from the opposite edge for the first few frames. With LEFT/RIGHT gravity a
                // negative offset always moves the window past the docked edge.
                layoutParams.x = targetX - panelSlideDistance()
                windowManager.addView(composeView, layoutParams)
                slidePanelIn(targetX)
                SidebarOverlay.notifySystemPrepared(context)
            }.onFailure {
                logger.e("wm.addView failed, bail out", it)
                removeView()
            }
        }
    }

    private fun panelSlideDistance(): Int {
        val screenWidth = context.resources.displayMetrics.widthPixels
        return maxOf(screenWidth / 3, 200)
    }

    private fun isOutside(view: View, event: MotionEvent): Boolean =
        event.x < 0f || event.y < 0f ||
                event.x >= view.width || event.y >= view.height

    private fun slidePanelIn(targetX: Int) {
        cancelSlideAnimation()
        val startX = layoutParams.x
        val animation = ValueAnimator.ofInt(startX, targetX).apply {
            duration = PANEL_ANIMATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                applyPanelX(animator.animatedValue as Int)
            }
        }
        slideAnimator = animation
        animation.start()
    }

    private fun applyPanelX(x: Int) {
        layoutParams.x = x
        runCatching {
            windowManager.updateViewLayout(composeView, layoutParams)
        }.onFailure { error ->
            logger.e("failed to animate sidebar position: ${error.message}")
        }
    }

    private fun cancelSlideAnimation() {
        val animator = slideAnimator
        slideAnimator = null
        animator?.cancel()
    }

    fun removeView() {
        if (disposed || isClosing) return
        logger.d("removeView")
        isShowing = false
        isClosing = true
        cancelSlideAnimation()
        handler.post { finishRemove() }
    }

    private fun finishRemove() {
        if (disposed) return
        disposed = true
        cancelSlideAnimation()
        if (composeView.parent != null) {
            runCatching {
                windowManager.removeViewImmediate(composeView)
            }.onFailure {
                logger.e("wm.removeViewImmediate failed", it)
            }
        }
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        callback.onRemove()
    }

    fun updateSidebarPosition() {
        val screenHeight = context.resources.displayMetrics.heightPixels
        val settings = FreeformSettings.read(context.contentResolver)
        panelWidthDpState.value = settings.panelWidthDp
        panelIconSizeDpState.value = settings.panelIconSizeDp
        val panelWidth = dpToPx(settings.panelWidthDp + SIDEBAR_PANEL_PADDING_DP)
        val panelHeight = dpToPx(
            settings.panelHeightDp + SIDEBAR_PANEL_PADDING_DP * 2
        ).coerceAtMost(screenHeight)

        sidebarPositionX = sharedPrefs.getInt(SidebarService.SIDELINE_POSITION_X, 1)
        sidebarPositionY = if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            sharedPrefs.getInt(SidebarService.SIDELINE_POSITION_Y_PORTRAIT, -screenHeight / 6)
        } else {
            0
        }

        layoutParams.apply {
            // Anchor the panel directly to the physical screen edge on the side the handle was
            // moved to. Using edge gravity keeps the card flush regardless of its measured width.
            gravity = (if (sidebarPositionX >= 0) Gravity.RIGHT else Gravity.LEFT) or
                    Gravity.CENTER_VERTICAL
            width = panelWidth
            height = panelHeight
            x = 0
            y = sidebarPositionY
        }

        logger.d("updateSidebarPosition: posX=$sidebarPositionX posY=$sidebarPositionY" +
                " lp.x=${layoutParams.x} lp.y=${layoutParams.y} height=${layoutParams.height}")

        if (isShowing) {
            handler.post {
                runCatching {
                    windowManager.updateViewLayout(composeView, layoutParams)
                }.onFailure { e ->
                    logger.e("failed to updateViewLayout: ${e.message}")
                }
            }
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * context.resources.displayMetrics.density).roundToInt()

    interface Callback {
        fun onRemove()
    }
}
