package com.ys.sidebar.service

import android.annotation.SuppressLint
import android.app.IActivityManager
import android.app.Service
import android.app.UserSwitchObserver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.Process
import android.os.ServiceManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.WindowManagerHidden.LayoutParams
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.android.internal.policy.SystemBarUtils
import com.ys.sidebar.R
import com.ys.sidebar.app.SidebarApplication
import com.ys.sidebar.ui.sidebar.FreeformSettings
import com.ys.sidebar.utils.Logger
import com.ys.sidebar.utils.SidebarOverlay
import kotlin.math.max
import kotlin.math.roundToInt

class SidebarService : Service(), SharedPreferences.OnSharedPreferenceChangeListener,
    GestureListener.Callback {
    private val logger = Logger(TAG)
    private lateinit var viewModel: ServiceViewModel
    private lateinit var windowManager: WindowManager
    private var iActivityManager: IActivityManager? = null
    private lateinit var sharedPrefs: SharedPreferences
    private var userId = 0
    private var serviceStarted = false
    private var showSideline = false
    private var isShowingSidebar = false
    private var isShowingSideline = false
    private var sidelinePositionX = 0
    private var sidelinePositionY = 0
    private var screenWidth = 0
    private var screenHeight = 0
    private var pillThicknessPx = 0
    private var pillHeightPx = 0
    private var sidelineWindowWidth = 0
    private var sidelineWindowHeight = 0
    private val layoutParams = LayoutParams()
    private val handler = Handler(Looper.getMainLooper())

    /**
     * The handle size lives in Settings.Global so the settings page can change it while this
     * service keeps running. Rebuild the overlay geometry whenever either key changes.
     */
    private val pillSettingsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.post { updatePillGeometry() }
        }
    }
    private val sideLineView by lazy {
        val gestureManager = MGestureManager(this@SidebarService, GestureListener(this@SidebarService))
        View(this).apply {
            setOnTouchListener { _, event ->
                gestureManager.onTouchEvent(event)
                true
            }
        }
    }

    private var sidebarView: SidebarView? = null

    private val userSwitchObserver = object : UserSwitchObserver() {
        override fun onUserSwitchComplete(newUserId: Int) {
            logger.d("onUserSwitchComplete($newUserId)")
            if (!showSideline) return
            if (newUserId != userId) {
                removeView()
            } else {
                showView()
            }
        }
    }

    private val isPortrait: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /**
     * Use the physical display bounds rather than the app's window metrics. The handle window is
     * laid out over the full display in both orientations, so its centre-based coordinates must
     * be calculated from the same size the window manager uses, including the bars and cutout
     * that the app window excludes (most noticeably the navigation bar on a landscape edge).
     */
    private fun refreshScreenSize(): Boolean {
        val previousWidth = screenWidth
        val previousHeight = screenHeight
        val bounds = runCatching {
            windowManager.maximumWindowMetrics.bounds
        }.getOrNull()
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            screenWidth = bounds.width()
            screenHeight = bounds.height()
        } else {
            screenWidth = resources.displayMetrics.widthPixels
            screenHeight = resources.displayMetrics.heightPixels
        }
        return screenWidth != previousWidth || screenHeight != previousHeight
    }

    private val sidelineX: Int
        // Window gravity is CENTER, so x is measured from the middle of the screen. Anchor the
        // drawn pill (not the wider touch window) a fixed distance from the edge, so a thicker
        // handle grows inward instead of being clipped off screen.
        get() = sidelinePositionX * (
                screenWidth / 2 - PILL_EDGE_MARGIN - pillThicknessPx / 2
                )

    companion object {
        private const val TAG = "SidebarService"
        // The touch window stays a little larger than the drawn handle so it is easy to grab,
        // but no wider than the old 32px band: a wider window used to swallow taps near the
        // screen edge, which made dialogs (such as the package installer) ignore their
        // right-hand buttons.
        private const val SIDELINE_MIN_WIDTH = 32
        private const val SIDELINE_TOUCH_INSET = 9
        private const val SIDELINE_ANIMATION_MS = 300L
        // Distance between the drawn handle and the screen edge. The old fixed 14x224px pill
        // had its outer edge 13px in from the side of the screen.
        private const val PILL_EDGE_MARGIN = 13

        //是否展示侧边条
        const val SIDELINE = "sideline"
        const val SIDELINE_POSITION_X = "sideline_position_x"
        const val SIDELINE_POSITION_Y_PORTRAIT = "sideline_position_y_portrait"
        const val SIDELINE_POSITION_Y_LANDSCAPE = "sideline_position_y_landscape"
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        userId = Process.myUserHandle().hashCode()
        if (userId != 0) {
            logger.d("not starting for non-system user $userId")
            stopSelf()
            return START_STICKY // this is just to skip the rest of the code
        }

        if (serviceStarted) return START_STICKY
        logger.d("starting service for user $userId")
        viewModel = ServiceViewModel(application)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        iActivityManager = runCatching {
            IActivityManager.Stub.asInterface(ServiceManager.getService(Context.ACTIVITY_SERVICE))
        }.getOrNull()
        refreshScreenSize()
        sharedPrefs = application.applicationContext.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)
        sharedPrefs.registerOnSharedPreferenceChangeListener(this)
        runCatching {
            iActivityManager?.registerUserSwitchObserver(userSwitchObserver, TAG)
        }.onFailure {
            logger.e("registerUserSwitchObserver unavailable: $it")
        }
        serviceStarted = true

        isShowingSidebar = false
        showSideline = sharedPrefs.getBoolean(SIDELINE, false)
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PILL_HEIGHT_DP),
            false,
            pillSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PILL_THICKNESS_DP),
            false,
            pillSettingsObserver
        )
        updatePillGeometry()
        logger.d("screenWidth=$screenWidth screenHeight=$screenHeight showSideline=$showSideline" +
                " pill=${pillThicknessPx}x$pillHeightPx window=${sidelineWindowWidth}x$sidelineWindowHeight")
        if (showSideline) showView()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        val sizeChanged = refreshScreenSize()
        // A UI-mode change (night colors) arrives here too, so rebuild the handle even when the
        // display size did not change.
        updatePillGeometry()
        if (!sizeChanged) {
            return
        }
        logger.d("onConfigChanged: screenWidth=$screenWidth height=$screenHeight" +
                " isShowingSideline=$isShowingSideline isShowingSidebar=$isShowingSidebar")

        if (showSideline) {
            updateSidelinePosition()
        }
        if (isShowingSidebar) {
            sidebarView?.updateSidebarPosition()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!serviceStarted) return
        sharedPrefs.unregisterOnSharedPreferenceChangeListener(this)
        contentResolver.unregisterContentObserver(pillSettingsObserver)
        runCatching {
            iActivityManager?.unregisterUserSwitchObserver(userSwitchObserver)
        }.onFailure {
            logger.e("unregisterUserSwitchObserver unavailable: $it")
        }
        removeView()
        viewModel.destroy()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        when (key) {
            SIDELINE -> {
                showSideline = sharedPrefs.getBoolean(SIDELINE, false)
                if (showSideline) {
                    showView()
                } else {
                    removeView()
                }
            }
        }
    }

    override fun showSidebar() {
        logger.d("showSidebar")
        if (isShowingSidebar) return
        sidebarView = createView().apply { showView() }
        isShowingSidebar = true
        animateHideSideline()
    }

    override fun beginMoveSideline() {
        logger.d("beginMoveSideline")
    }

    /**
     * @param xChanged x轴变化
     * @param yChanged y轴变化
     * @param positionX 触摸的x轴绝对位置。用来判断是否需要变化侧边条展示位置
     * @param positionY 触摸的y轴绝对位置
     */
    override fun moveSideline(xChanged: Int, yChanged: Int, touchX: Int, touchY: Int) {
        sidelinePositionX = if (touchX > screenWidth / 2) 1 else -1
        layoutParams.apply {
            x = sidelineX
            y = layoutParams.y + yChanged
        }
        updateViewLayout()
    }

    override fun endMoveSideline() {
        logger.d("endMoveSideline")
        layoutParams.apply {
            y = constrainY(y)
        }
        updateViewLayout()
        setIntSp(SIDELINE_POSITION_X, sidelinePositionX)
        if (isPortrait) {
            setIntSp(SIDELINE_POSITION_Y_PORTRAIT, layoutParams.y)
        } else {
            setIntSp(SIDELINE_POSITION_Y_LANDSCAPE, layoutParams.y)
        }
    }

    private fun constrainY(y: Int): Int {
        // Avoid moving sideline into statusbar or navbar region
        val sbHeight = runCatching { SystemBarUtils.getStatusBarHeight(this) }.getOrDefault(0)
        val navbarHeight = if (isPortrait) {
            val resId = resources.getIdentifier(
                "navigation_bar_height", "dimen", "android"
            )
            if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        } else {
            0
        }
        val newY = y.coerceIn(
            -(screenHeight / 2 - sbHeight - sidelineWindowHeight / 2),
            screenHeight / 2 - navbarHeight - sidelineWindowHeight / 2
        )
        logger.d("constrainY: $y -> $newY")
        return newY
    }

    private fun createView() =
        SidebarView(this@SidebarService, viewModel, object : SidebarView.Callback {
            override fun onRemove() {
                logger.d("sidebar view removed")
                sidebarView = null
                if (isShowingSidebar && showSideline) animateShowSideline()
                isShowingSidebar = false
            }
        })

    /**
     * Read the handle size from the shared settings and rebuild the overlay around it. The touch
     * window keeps a small transparent margin, while the drawn pill is exactly the configured
     * thickness and length.
     */
    private fun updatePillGeometry() {
        val settings = FreeformSettings.read(contentResolver)
        pillThicknessPx = dpToPx(settings.pillThicknessDp).coerceAtLeast(1)
        pillHeightPx = dpToPx(settings.pillHeightDp).coerceAtLeast(1)
        sidelineWindowWidth =
            max(SIDELINE_MIN_WIDTH, pillThicknessPx + SIDELINE_TOUCH_INSET * 2)
        sidelineWindowHeight = pillHeightPx + SIDELINE_TOUCH_INSET * 2

        val horizontalInset = (sidelineWindowWidth - pillThicknessPx) / 2
        val verticalInset = (sidelineWindowHeight - pillHeightPx) / 2
        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pillThicknessPx / 2f
            setColor(ContextCompat.getColor(this@SidebarService, R.color.sidebar_pill))
        }
        sideLineView.background =
            InsetDrawable(pill, horizontalInset, verticalInset, horizontalInset, verticalInset)
        sideLineView.setSystemGestureExclusionRects(
            listOf(Rect(0, 0, sidelineWindowWidth, sidelineWindowHeight))
        )

        layoutParams.width = sidelineWindowWidth
        layoutParams.height = sidelineWindowHeight
        if (isShowingSideline) {
            if (isShowingSidebar) {
                // The sidebar panel is open, so the handle is parked off screen at its old width.
                sideLineView.translationX = sidelinePositionX * sidelineWindowWidth.toFloat()
            }
            updateSidelinePosition()
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).roundToInt()

    /**
     * 启动侧边条
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun showView() {
        if (isShowingSideline) return

        logger.d("showView")
        // A previous hide animation may have left the view translated off screen.
        sideLineView.translationX = 0f

        layoutParams.apply {
            type = LayoutParams.TYPE_APPLICATION_OVERLAY
            width = sidelineWindowWidth
            height = sidelineWindowHeight
            flags = LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_HARDWARE_ACCELERATED
            format = PixelFormat.RGBA_8888
            windowAnimations = android.R.style.Animation_Dialog
            SidebarOverlay.applySystemFlag(this)
        }

        sideLineView.setSystemGestureExclusionRects(
            listOf(Rect(0, 0, sidelineWindowWidth, sidelineWindowHeight))
        )

        updateSidelinePosition()

        isShowingSideline = true
        handler.post {
            runCatching {
                windowManager.addView(sideLineView, layoutParams)
                viewModel.registerCallbacks()
                // Settings may already be in front; ask system_server to exempt the new session.
                SidebarOverlay.notifySystemPrepared(this)
            }.onFailure { e ->
                logger.e("failed to add sideline view: ", e)
                isShowingSideline = false
            }
        }
    }

    private fun updateSidelinePosition() {
        sidelinePositionX = sharedPrefs.getInt(SIDELINE_POSITION_X, 1)
        sidelinePositionY =
            if (isPortrait)
                sharedPrefs.getInt(SIDELINE_POSITION_Y_PORTRAIT, -screenHeight / 6)
            else
                sharedPrefs.getInt(SIDELINE_POSITION_Y_LANDSCAPE, -screenHeight / 6)

        layoutParams.apply {
            x = sidelineX
            y = constrainY(sidelinePositionY)
            logger.d("updateSidelinePosition: ($x,$y)")

            // Match portrait in landscape too: the full-physical-display frame keeps the
            // centre-based handle coordinates and touch slot identical on both sides. Using
            // SHORT_EDGES/LAYOUT_IN_SCREEN in landscape shifted the window with the navigation
            // bar and cutout, so the drawn pill and its touch target no longer lined up.
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            flags = (flags and LayoutParams.FLAG_LAYOUT_IN_SCREEN.inv()) or
                LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }

        if (isShowingSideline) {
            updateViewLayout()
        }
    }

    private fun updateViewLayout() {
        handler.post {
            runCatching {
                windowManager.updateViewLayout(sideLineView, layoutParams)
            }.onFailure { e ->
                logger.e("failed to updateViewLayout: ", e)
            }
        }
    }

    private fun removeView() {
        logger.d("removeView")
        viewModel.unregisterCallbacks()

        if (isShowingSideline) {
            isShowingSideline = false
            handler.post {
                runCatching {
                    windowManager.removeViewImmediate(sideLineView)
                }.onFailure { e ->
                    logger.e("failed to remove sideline view: ${e.message}")
                }
            }
        }

        sidebarView?.removeView(animate = false) ?: logger.d("sidebarView is null")
    }

    private fun animateHideSideline() {
        logger.d("animateHideSideline")
        sideLineView.animate().cancel()
        sideLineView.animate()
            .translationX(sidelinePositionX * 1.0f * sidelineWindowWidth)
            .setDuration(SIDELINE_ANIMATION_MS)
            .setInterpolator(AccelerateInterpolator())
            .start()
    }

    private fun animateShowSideline() {
        logger.d("animateShowSideline")
        sideLineView.animate().cancel()
        sideLineView.animate()
            .translationX(0f)
            .setDuration(SIDELINE_ANIMATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun setIntSp(name: String, value: Int) {
        sharedPrefs.edit().apply {
            putInt(name, value)
            apply()
        }
    }
}
