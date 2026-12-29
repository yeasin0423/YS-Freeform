package com.ys.sidebar.service

import android.annotation.SuppressLint
import android.app.IActivityManager
import android.app.Service
import android.app.UserSwitchObserver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.view.WindowInsets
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
    private var isSidelineViewAdded = false
    // Runtime permission prompts are modal system windows; hide the handle while one is showing
    // so the overlay cannot make the prompt refuse Allow/Deny touches.
    private var isSidelineSuppressed = false
    private var sidelinePositionX = 0
    private var sidelinePositionY = 0
    private var screenWidth = 0
    private var screenHeight = 0
    private var pillThicknessPx = 0
    private var pillHeightPx = 0
    private var sidelineWindowWidth = 0
    private var sidelineWindowHeight = 0
    // Last region sent to system_server. Initialized to a value no real publish uses so the first
    // sync always clears any stale region left behind by a previous service instance.
    private var edgeGestureSide = Int.MIN_VALUE
    private var edgeGestureLeft = 0
    private var edgeGestureTop = 0
    private var edgeGestureRight = 0
    private var edgeGestureBottom = 0
    private val layoutParams = LayoutParams()
    private val handler = Handler(Looper.getMainLooper())

    /**
     * The handle size, panel size and the system back-gesture sensitivity all affect the overlay
     * geometry. Rebuild the handle and any open panel when one of those settings changes while
     * the service keeps running.
     */
    private val layoutSettingsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.post {
                updatePillGeometry()
                if (isShowingSidebar) {
                    sidebarView?.updateSidebarPosition()
                }
            }
        }
    }
    /**
     * Receives open requests from the system-server input filter and suppression changes while
     * a runtime permission prompt is on screen.
     */
    private val sidebarReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                ACTION_OPEN_SIDEBAR -> handler.post {
                    if (showSideline && isShowingSideline && !isShowingSidebar &&
                        !isSidelineSuppressed
                    ) {
                        showSidebar()
                    }
                }
                ACTION_SET_SIDEBAR_SUPPRESSED -> {
                    val suppressed = intent.getBooleanExtra(EXTRA_SUPPRESSED, false)
                    handler.post { setSidelineSuppressed(suppressed) }
                }
            }
        }
    }
    private val sideLineView by lazy {
        val gestureManager = MGestureManager(
            this@SidebarService,
            GestureListener(this@SidebarService, this@SidebarService)
        )
        View(this).apply {
            setOnTouchListener { _, event ->
                gestureManager.onTouchEvent(event)
                true
            }
            // setSystemGestureExclusionRects is dropped before the view has a handler, so publish
            // the exclusion again whenever the attached window finishes a layout pass.
            addOnLayoutChangeListener { _, _, _, right, bottom, _, _, _, _ ->
                if (right > 0 && bottom > 0) {
                    updateGestureExclusion()
                }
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
        // window's outer edge to the physical display edge; the transparent touch area and the
        // drawn pill both grow inward from there.
        get() = sidelinePositionX * (screenWidth / 2 - sidelineWindowWidth / 2)

    companion object {
        private const val TAG = "SidebarService"
        // Keep the touch window small (about the same as the old 32px band). A wider window
        // swallowed taps near the edge, so package-installer buttons and similar controls ignored
        // touches. The rest of the back-gesture band is handled by the system input filter.
        private const val SIDELINE_MIN_WIDTH = 32
        // Transparent grab margin around the drawn pill in pixels.
        private const val SIDELINE_TOUCH_INSET = 9
        private const val SIDELINE_ANIMATION_MS = 300L
        // Fallback edge width when the framework has no back-gesture inset configured, plus a
        // little slack so the input filter covers the full system back gesture next to the handle.
        private const val DEFAULT_BACK_GESTURE_INSET_DP = 24
        private const val EDGE_GESTURE_SAFETY_DP = 4
        private const val BACK_GESTURE_SCALE_LEFT = "back_gesture_inset_scale_left"
        private const val BACK_GESTURE_SCALE_RIGHT = "back_gesture_inset_scale_right"
        const val ACTION_OPEN_SIDEBAR = "com.ys.sidebar.OPEN_SIDEBAR"
        private const val ACTION_SET_SIDEBAR_SUPPRESSED = "com.ys.sidebar.SET_SIDEBAR_SUPPRESSED"
        private const val EXTRA_SUPPRESSED = "suppressed"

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
        runCatching {
            val filter = IntentFilter().apply {
                addAction(ACTION_OPEN_SIDEBAR)
                addAction(ACTION_SET_SIDEBAR_SUPPRESSED)
            }
            registerReceiver(sidebarReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        }.onFailure {
            logger.e("register sidebarReceiver failed: $it")
        }

        isShowingSidebar = false
        showSideline = sharedPrefs.getBoolean(SIDELINE, false)
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PILL_HEIGHT_DP),
            false,
            layoutSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PILL_THICKNESS_DP),
            false,
            layoutSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PANEL_WIDTH_DP),
            false,
            layoutSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PANEL_HEIGHT_DP),
            false,
            layoutSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(FreeformSettings.KEY_PANEL_ICON_SIZE_DP),
            false,
            layoutSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(BACK_GESTURE_SCALE_LEFT),
            false,
            layoutSettingsObserver
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(BACK_GESTURE_SCALE_RIGHT),
            false,
            layoutSettingsObserver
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
        contentResolver.unregisterContentObserver(layoutSettingsObserver)
        runCatching { unregisterReceiver(sidebarReceiver) }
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
        if (isShowingSidebar || isSidelineSuppressed) return
        isShowingSidebar = true
        sidebarView = createView().apply { showView() }
        setSidelineTouchable(false)
        animateHideSideline()
    }

    private fun setSidelineSuppressed(suppressed: Boolean) {
        if (isSidelineSuppressed == suppressed) return
        isSidelineSuppressed = suppressed
        logger.d("setSidelineSuppressed($suppressed)")
        if (suppressed) {
            // The permission prompt is modal. If the launcher panel happens to be open, close it
            // too so no overlay remains above the prompt.
            if (isShowingSidebar) {
                sidebarView?.removeView()
            }
            removeSidelineWindow()
        } else {
            restoreSidelineIfAllowed()
        }
    }

    /**
     * Removes the handle window entirely while a permission prompt is visible. Making it merely
     * non-touchable is not enough: WindowManager/InputDispatcher still consider any visible
     * overlay above the prompt as obscuring it, which makes the prompt ignore touches.
     */
    private fun removeSidelineWindow() {
        sideLineView.animate().cancel()
        if (isShowingSideline) {
            isShowingSideline = false
            if (isSidelineViewAdded) {
                isSidelineViewAdded = false
                handler.post {
                    runCatching {
                        windowManager.removeViewImmediate(sideLineView)
                    }.onFailure { e ->
                        logger.e("failed to remove suppressed sideline view: ${e.message}")
                    }
                }
            }
        }
        syncSidebarEdgeGesture()
    }

    private fun restoreSidelineIfAllowed() {
        if (!serviceStarted || !showSideline || isShowingSidebar || isSidelineSuppressed) return
        if (!isShowingSideline) {
            showView()
        } else {
            setSidelineTouchable(true)
            animateShowSideline()
        }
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
        val newPositionX = if (touchX > screenWidth / 2) 1 else -1
        if (newPositionX != sidelinePositionX) {
            sidelinePositionX = newPositionX
            refreshSidelineGeometry()
        }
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
        syncSidebarEdgeGesture()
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
                val wasPanelOpen = isShowingSidebar
                isShowingSidebar = false
                if (wasPanelOpen && isShowingSideline && showSideline && !isSidelineSuppressed) {
                    setSidelineTouchable(true)
                    animateShowSideline()
                } else {
                    restoreSidelineIfAllowed()
                }
            }
        })

    /**
     * Read the handle size from the shared settings and rebuild the overlay around it.
     */
    private fun updatePillGeometry() {
        val settings = FreeformSettings.read(contentResolver)
        pillThicknessPx = dpToPx(settings.pillThicknessDp).coerceAtLeast(1)
        pillHeightPx = dpToPx(settings.pillHeightDp).coerceAtLeast(1)
        refreshSidelineGeometry()
        if (isShowingSideline) {
            if (isShowingSidebar) {
                // The sidebar panel is open, so the handle is parked off screen at its new width.
                sideLineView.translationX = sidelinePositionX * sidelineWindowWidth.toFloat()
            }
            updateSidelinePosition()
        }
    }

    /**
     * Rebuild the handle window for the current pill size and screen side.
     *
     * The window's outer edge sits flush with the display edge and stays only a little wider than
     * the drawn pill, so ordinary touches just inside the edge still pass through to the app.
     * The wider system back-gesture band beside it is published to the system-server input filter,
     * which turns inward swipes there into the same sidebar open action without a touchable
     * overlay swallowing taps.
     */
    private fun refreshSidelineGeometry() {
        val isRight = sidelinePositionX >= 0
        sidelineWindowWidth = maxOf(
            SIDELINE_MIN_WIDTH,
            pillThicknessPx + SIDELINE_TOUCH_INSET * 2
        )
        sidelineWindowHeight = pillHeightPx + SIDELINE_TOUCH_INSET * 2

        val innerInset = (sidelineWindowWidth - pillThicknessPx).coerceAtLeast(0)
        val verticalInset = (sidelineWindowHeight - pillHeightPx) / 2
        val leftInset = if (isRight) innerInset else 0
        val rightInset = if (isRight) 0 else innerInset
        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pillThicknessPx / 2f
            setColor(ContextCompat.getColor(this@SidebarService, R.color.sidebar_pill))
        }
        sideLineView.background =
            InsetDrawable(pill, leftInset, verticalInset, rightInset, verticalInset)

        layoutParams.width = sidelineWindowWidth
        layoutParams.height = sidelineWindowHeight
        updateGestureExclusion()
        syncSidebarEdgeGesture()
    }

    /**
     * Width of the system back-gesture zone measured inward from the current handle side. The
     * framework reports the effective gesture inset (including cutout/landscape differences), and
     * the configured back inset scaled by the user's sensitivity covers older/vendor paths where
     * that inset is not populated.
     */
    private fun edgeGestureBandWidth(isRight: Boolean): Int {
        val systemInset = runCatching {
            windowManager.maximumWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures())
        }.getOrNull()?.let { if (isRight) it.right else it.left } ?: 0

        val resId = resources.getIdentifier("config_backGestureInset", "dimen", "android")
        val configured = if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        val baseInset = if (configured > 0) configured else dpToPx(DEFAULT_BACK_GESTURE_INSET_DP)
        val scaleKey = if (isRight) BACK_GESTURE_SCALE_RIGHT else BACK_GESTURE_SCALE_LEFT
        val scale = runCatching {
            Settings.Secure.getFloat(contentResolver, scaleKey, 1.0f)
        }.getOrDefault(1.0f).coerceIn(0.5f, 2.0f)
        return maxOf(systemInset, (baseInset * scale).roundToInt())
    }

    /**
     * Exclude the whole handle window from edge-back gestures while it is visible. When the sidebar
     * panel is open the handle is hidden and non-touchable, so it must not keep blocking back.
     */
    private fun updateGestureExclusion() {
        if (sidelineWindowWidth <= 0 || sidelineWindowHeight <= 0) return
        val rects: List<Rect> = if (isShowingSidebar) {
            emptyList()
        } else {
            listOf(Rect(0, 0, sidelineWindowWidth, sidelineWindowHeight))
        }
        sideLineView.setSystemGestureExclusionRects(rects)
    }

    private fun setSidelineTouchable(touchable: Boolean) {
        layoutParams.flags = if (touchable) {
            layoutParams.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            layoutParams.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (isShowingSideline) {
            updateViewLayout()
        }
        updateGestureExclusion()
        syncSidebarEdgeGesture()
    }

    /**
     * Publish the part of the system back-gesture band that lies inward of the narrow handle
     * window. The input filter consumes inward swipes there and leaves taps untouched, so app
     * controls near the screen edge keep working.
     */
    private fun syncSidebarEdgeGesture() {
        if (!serviceStarted || !showSideline || !isShowingSideline || isShowingSidebar ||
            isSidelineSuppressed ||
            sidelinePositionX == 0 || sidelineWindowWidth <= 0 || sidelineWindowHeight <= 0
        ) {
            publishSidebarEdgeGesture(0, 0, 0, 0, 0)
            return
        }
        val isRight = sidelinePositionX >= 0
        val bandWidth = edgeGestureBandWidth(isRight) + dpToPx(EDGE_GESTURE_SAFETY_DP)
        if (bandWidth <= sidelineWindowWidth) {
            publishSidebarEdgeGesture(0, 0, 0, 0, 0)
            return
        }
        val side = if (isRight) 1 else -1
        val left = if (isRight) screenWidth - bandWidth else sidelineWindowWidth
        val right = if (isRight) screenWidth - sidelineWindowWidth else bandWidth
        val top = (screenHeight - sidelineWindowHeight) / 2 + layoutParams.y
        val bottom = top + sidelineWindowHeight
        publishSidebarEdgeGesture(side, left, top, right, bottom)
    }

    /**
     * Sends the region only when it actually changed. Geometry is refreshed often (layout passes,
     * rotations, setting changes), and each publish is a broadcast to the core app.
     */
    private fun publishSidebarEdgeGesture(
        side: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        if (side == edgeGestureSide && left == edgeGestureLeft && top == edgeGestureTop &&
            right == edgeGestureRight && bottom == edgeGestureBottom
        ) {
            return
        }
        edgeGestureSide = side
        edgeGestureLeft = left
        edgeGestureTop = top
        edgeGestureRight = right
        edgeGestureBottom = bottom
        SidebarOverlay.updateEdgeGestureRegion(this, side, left, top, right, bottom)
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).roundToInt()

    /**
     * 启动侧边条
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun showView() {
        if (isShowingSideline || isSidelineSuppressed) return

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

        updateSidelinePosition()

        isShowingSideline = true
        handler.post {
            if (isSidelineSuppressed || !isShowingSideline) return@post
            runCatching {
                windowManager.addView(sideLineView, layoutParams)
                isSidelineViewAdded = true
                // Publish the exclusion again now that the view has a window handler.
                sideLineView.post { updateGestureExclusion() }
                syncSidebarEdgeGesture()
                viewModel.registerCallbacks()
                // Settings may already be in front; ask system_server to exempt the new session.
                SidebarOverlay.notifySystemPrepared(this)
            }.onFailure { e ->
                logger.e("failed to add sideline view: ", e)
                isShowingSideline = false
                syncSidebarEdgeGesture()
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
        refreshSidelineGeometry()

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
        syncSidebarEdgeGesture()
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
            if (isSidelineViewAdded) {
                isSidelineViewAdded = false
                handler.post {
                    runCatching {
                        windowManager.removeViewImmediate(sideLineView)
                    }.onFailure { e ->
                        logger.e("failed to remove sideline view: ${e.message}")
                    }
                }
            }
        }
        syncSidebarEdgeGesture()

        sidebarView?.removeView() ?: logger.d("sidebarView is null")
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
