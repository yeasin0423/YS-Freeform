package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Process
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.IRotationWatcher
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.android.server.LocalServices
import com.android.server.ServiceThread
import com.android.server.wm.WindowManagerInternal
import com.ys.freeform.IYSFreeformDisplayCallback
import com.ys.freeform.server.util.Debug.dlog
import com.ys.freeform.server.YSFreeformServiceHolder
import com.ys.freeform.server.SystemServiceHolder
import com.ys.freeform.server.ActivityRelaunchGuard
import com.ys.freeform.server.util.dpToPx
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class FreeformWindow(
    private val handler: Handler,
    val context: Context,
    private val appConfig: AppConfig,
    val freeformConfig: FreeformConfig
): TextureView.SurfaceTextureListener, IYSFreeformDisplayCallback.Stub(), View.OnTouchListener {

    var freeformTaskStackListener: FreeformTaskStackListener? = null
    /** Task removal can be reported more than once; tear the window down only on the first one. */
    private val destroyed = AtomicBoolean(false)
    private val viewRemoved = AtomicBoolean(false)
    private val displayReleased = AtomicBoolean(false)
    private val taskRemovalTimeout = Runnable {
        // The task manager should notify us, but never leave the display (and an app that
        // could be reparented to the main display) hanging around if it does not.
        releaseDisplay("task removal timeout")
    }
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val windowManagerInt = LocalServices.getService(WindowManagerInternal::class.java)
    val windowParams = WindowManager.LayoutParams()
    private val resourceHolder = RemoteResourceHolder(context, FREEFORM_PACKAGE)
    lateinit var freeformLayout: ViewGroup
    lateinit var freeformRootView: ViewGroup
    lateinit var freeformView: TextureView
    private lateinit var topControlsView: View
    private lateinit var bottomControlsView: View
    private lateinit var iconView: ImageView
    private lateinit var minimizedCloseView: ImageView
    private var contentBackground: Drawable? = null
    var displayId = Display.INVALID_DISPLAY
    var defaultDisplayWidth = context.resources.displayMetrics.widthPixels
    var defaultDisplayHeight = context.resources.displayMetrics.heightPixels
    private val hangUpGestureListener = HangUpGestureListener(this)
    private val destroyRunnable = Runnable { destroy("destroyRunnable", true) }
    private val releaseDisplayRunnable = Runnable {
        Log.i(TAG, "releaseDisplayRunnable: release ${getFreeformId()}, displayId=$displayId")
        runCatching {
            YSFreeformServiceHolder.releaseFreeform(this@FreeformWindow)
        }.onFailure { exception ->
            Log.e(TAG, "releaseFreeform failed", exception)
        }
        Log.i(TAG, "releaseDisplayRunnable: display released")
        handler.post { removeView(false) }
        // Do not call ServiceThread.quitSafely() here: HandlerThread.quitSafely() returns boolean
        // on Android 16, while the compile-time stub used to declare void, so the hidden-class call
        // was linked as quitSafely()V and threw NoSuchMethodError inside system_server. Going
        // through the public Looper API keeps the descriptor stable.
        runCatching { workerHandler.looper.quitSafely() }
            .onFailure { Log.e(TAG, "quit worker looper failed", it) }
    }
    /**
     * For calls into the activity task manager and the display manager: those are synchronous and
     * can block for seconds while the window manager lock is held. Running them on [handler] would
     * stop us from reading this window's input channel, which ANRs the window.
     */
    private val workerThread =
        ServiceThread("FreeformWindow", Process.THREAD_PRIORITY_DISPLAY, false /*allowIo*/)
            .apply { start() }
    private val workerHandler = workerThread.threadHandler

    private val rotationWatcher = object : IRotationWatcher.Stub() {
        override fun onRotationChanged(rotation: Int) {
            dlog(TAG, "onRotationChanged($rotation)")
            handler.post {
                runCatching {
                    defaultDisplayWidth = context.resources.displayMetrics.widthPixels
                    defaultDisplayHeight = context.resources.displayMetrics.heightPixels
                    // Device rotation must not rotate the freeform window. Keep its portrait
                    // shape and shrink it just enough to fit the new screen. The virtual display
                    // itself is left untouched so the app does not get a configuration change.
                    measureSize()
                    if (freeformConfig.isHangUp) {
                        updateHangUpSize()
                        toHangUp()
                    } else if (freeformConfig.isIconified) {
                        clampIconifiedPosition()
                        runCatching {
                            windowManager.updateViewLayout(freeformLayout, windowParams)
                        }.onFailure { Log.e(TAG, "rotation icon update failed", it) }
                    } else {
                        changeOrientation()
                        ensureFreeformInSafeArea()
                        updateScaleForHostSize()
                    }
                }.onFailure { Log.e(TAG, "onRotationChanged handling failed", it) }
            }
        }
    }

    companion object {
        private const val TAG = "YS-Freeform/FreeformWindow"
        private const val FREEFORM_PACKAGE = "com.ys.freeform"
        private const val FREEFORM_LAYOUT = "view_freeform"
        private const val WINDOW_DESTROY_WAIT_MS = 10000L
        // Long enough for the transition that moves the task off this display to finish.
        private const val DISPLAY_RELEASE_DELAY_MS = 500L
        // Closing an app should finish its task while it is still on the virtual display.
        // Wait for that removal before pulling the display down; otherwise the task is
        // reparented to the main display for a frame and flashes fullscreen over the launcher.
        private const val TASK_REMOVAL_TIMEOUT_MS = 1500L
        private const val SIDEBAR_PACKAGE = "com.ys.sidebar"
        private const val ALL_APP_ACTIVITY = "com.ys.sidebar.ui.all_app.AllAppActivity"
        // The minimized window is a live, scaled-down copy of the real window. Cap it at about a
        // third of the screen and inset it slightly from the edge it is docked to.
        private const val MINIMIZED_MAX_SCREEN_FRACTION = 0.32f
        private const val MINIMIZED_EDGE_MARGIN_DP = 16
        private const val MINIMIZED_VERTICAL_MARGIN_DP = 8
        // Minimize-to-icon keeps a single floating app badge instead of the live miniature.
        private const val ICON_SIZE_DP = 56
        private const val ICON_EDGE_MARGIN_DP = 16
        // The window keeps the screen's width and uses a slightly shorter height.
        private const val WINDOW_WIDTH_FRACTION = 0.6f
        private const val WINDOW_HEIGHT_FRACTION = 0.53f
        // Total height of the floating control strips above and below the content (2 x 32dp in
        // dimens.xml). Used as a fallback when the controls are hidden and have no measured height.
        private const val CONTROL_STRIP_TOTAL_DP = 64
        // Small breathing room between the whole floating window (including its control strips)
        // and the screen edges. Mainly matters in landscape, where the window is height-bound.
        private const val SAFE_AREA_MARGIN_DP = 4
    }

    init {
        if (YSFreeformServiceHolder.ping()) {
            Log.i(TAG, "FreeformWindow init")
            populateFreeformConfig()
            handler.post {
                runCatching { addFreeformView() }
                    .onSuccess { added ->
                        if (!added) runCatching { destroy("init:addFreeform failed") }
                    }
                    .onFailure { error ->
                        Log.e(TAG, "addFreeformView failed", error)
                        runCatching { destroy("init:addFreeform failed") }
                    }
            }
        } else {
            destroy("init:service not running")
            // NOT RUNNING !!!
        }
    }

    override fun onDisplayPaused() {
        //NOT USED
    }

    override fun onDisplayResumed() {
        //NOT USED
    }

    override fun onDisplayStopped() {
        //NOT USED
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        dlog(TAG, "onSurfaceTextureAvailable width:$width height:$height")
        if (displayId < 0) {
            runCatching {
                YSFreeformServiceHolder.createDisplay(
                    freeformConfig, appConfig, Surface(surfaceTexture), this
                )
            }.onFailure { error ->
                Log.e(TAG, "createDisplay failed", error)
                runCatching { destroy("onSurfaceTextureAvailable:createDisplay failed") }
            }
        }
        runCatching {
            surfaceTexture.setDefaultBufferSize(freeformConfig.freeformWidth, freeformConfig.freeformHeight)
        }.onFailure { Log.e(TAG, "setDefaultBufferSize failed", it) }
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        runCatching {
            surfaceTexture.setDefaultBufferSize(freeformConfig.freeformWidth, freeformConfig.freeformHeight)
        }.onFailure { Log.e(TAG, "setDefaultBufferSize failed", it) }
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        return true
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        //NOT USED
    }

    override fun onDisplayAdd(displayId: Int) {
        Log.i(TAG, "onDisplayAdd displayId=$displayId, $appConfig")
        handler.post {
            runCatching {
                this.displayId = displayId
                freeformTaskStackListener = FreeformTaskStackListener(displayId, this)
                SystemServiceHolder.activityTaskManager.registerTaskStackListener(freeformTaskStackListener)
                if (appConfig.taskId != -1) {
                    dlog(TAG, "moving taskId=${appConfig.taskId} to freeform display")
                    // The freeform display reports no touchscreen (it has no physical input
                    // device), so moving the task changes CONFIG_TOUCHSCREEN. Mark it handled on
                    // the live activities first, otherwise apps that do not list `touchscreen`
                    // in configChanges are recreated.
                    ActivityRelaunchGuard.markTouchscreenHandled(appConfig.taskId)
                    freeformTaskStackListener!!.taskId = appConfig.taskId
                    runCatching {
                        // TODO: find a new way for this since getTaskDescription was removed in fwb commit a7cae90a991e
                        // if (SystemServiceHolder.activityTaskManager.getTaskDescription(appConfig.taskId) == null) {
                        //     throw Exception("stale task")
                        // }
                        SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(appConfig.taskId, displayId)
                    }
                    .onFailure { e ->
                        Log.e(TAG, "failed to move task ${appConfig.taskId}: $e, fallback to startApp")
                        startApp()
                    }
                } else if (appConfig.userId == -100) {
                    if (appConfig.pendingIntent == null) destroy("onDisplayAdd:userId=-100, but pendingIntent is null")
                    else {
                        YSFreeformServiceHolder.startPendingIntent(appConfig.pendingIntent, displayId)
                    }
                } else {
                    startApp()
                }
            }.onFailure { error ->
                Log.e(TAG, "onDisplayAdd failed", error)
                runCatching { destroy("onDisplayAdd failed") }
            }
        }
    }

    private fun startApp() {
        if (displayId == Display.INVALID_DISPLAY) {
            Log.e(TAG, "cannot startApp: displayId not yet set!")
            return
        }
        if (YSFreeformServiceHolder.startApp(context, appConfig, displayId).not())
            destroy("startApp failed")
    }

    /**
     * YS-Freeform exposes a secure-content listener on WindowManagerInternal. AOSP/GSI does
     * not, so register it reflectively and simply skip the feature when it is unavailable.
     */
    private val secureContentListener: Any? by lazy {
        runCatching {
            val listenerClass = Class.forName(
                "com.android.server.wm.WindowManagerInternal\$DisplaySecureContentListener"
            )
            java.lang.reflect.Proxy.newProxyInstance(
                listenerClass.classLoader,
                arrayOf(listenerClass)
            ) { proxy, method, args ->
                when (method.name) {
                    "onDisplayHasSecureWindowOnScreenChanged" -> {
                        val changedDisplayId = args?.getOrNull(0) as? Int
                        val hasSecureWindowOnScreen = args?.getOrNull(1) as? Boolean
                        if (changedDisplayId != null && hasSecureWindowOnScreen != null) {
                            handler.post {
                                runCatching {
                                    if (changedDisplayId != displayId) return@post
                                    windowParams.flags = if (hasSecureWindowOnScreen) {
                                        windowParams.flags or WindowManager.LayoutParams.FLAG_SECURE
                                    } else {
                                        windowParams.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                                    }
                                    windowManager.updateViewLayout(freeformLayout, windowParams)
                                }.onFailure { Log.e(TAG, "secure content update failed: $it") }
                            }
                        }
                        null
                    }
                    // WindowManagerService keeps these listeners in an ArraySet, which calls
                    // hashCode() (and equals() when removing) on the proxy. If the handler
                    // returns null for hashCode(), the lookup unboxes it and throws a
                    // NullPointerException inside system_server.
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> "YSFreeformDisplaySecureContentListener"
                    else -> null
                }
            }
        }.onFailure {
            Log.w(TAG, "secure-content listener unavailable on this framework", it.cause ?: it)
        }.getOrNull()
    }

    private fun registerSecureContentListener() {
        val listener = secureContentListener ?: return
        runCatching {
            val listenerClass = listener.javaClass.interfaces.first()
            Class.forName("com.android.server.wm.WindowManagerInternal")
                .getMethod("registerDisplaySecureContentListener", listenerClass)
                .invoke(windowManagerInt, listener)
        }.onFailure {
            Log.w(TAG, "registerDisplaySecureContentListener unavailable", it.cause ?: it)
        }
    }

    private fun unregisterSecureContentListener() {
        val listener = secureContentListener ?: return
        runCatching {
            val listenerClass = listener.javaClass.interfaces.first()
            Class.forName("com.android.server.wm.WindowManagerInternal")
                .getMethod("unregisterDisplaySecureContentListener", listenerClass)
                .invoke(windowManagerInt, listener)
        }.onFailure {
            Log.w(TAG, "unregisterDisplaySecureContentListener unavailable", it.cause ?: it)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        // This runs on a system_server handler. A forwarding failure must only be logged.
        runCatching {
            val pointerCoords: Array<MotionEvent.PointerCoords?> = arrayOfNulls(event.pointerCount)
            val pointerProperties: Array<MotionEvent.PointerProperties?> = arrayOfNulls(event.pointerCount)
            for (i in 0 until event.pointerCount) {
                val oldCoords = MotionEvent.PointerCoords()
                val pointerProperty = MotionEvent.PointerProperties()
                event.getPointerCoords(i, oldCoords)
                event.getPointerProperties(i, pointerProperty)
                pointerCoords[i] = oldCoords
                pointerCoords[i]!!.apply {
                    x = oldCoords.x * freeformConfig.scale
                    y = oldCoords.y * freeformConfig.scale
                }
                pointerProperties[i] = pointerProperty
            }

            val newEvent = MotionEvent.obtain(
                event.downTime,
                event.eventTime,
                event.action,
                event.pointerCount,
                pointerProperties,
                pointerCoords,
                event.metaState,
                event.buttonState,
                event.xPrecision,
                event.yPrecision,
                event.deviceId,
                event.edgeFlags,
                event.source,
                event.flags
            )
            try {
                YSFreeformServiceHolder.touch(newEvent, displayId)
            } finally {
                newEvent.recycle()
            }
        }.onFailure { Log.e(TAG, "touch forwarding failed", it) }
        return true
    }

    /**
     * get freeform screen dimen / freeform view dimen
     */
    private fun populateFreeformConfig() {
        measureSize()
        measureScale()
        context.display?.let { display ->
            freeformConfig.refreshRate = display.refreshRate
        }
        freeformConfig.presentationDeadlineNanos = 16666666L // one frame at 60Hz
        dlog(TAG, "populateFreeformConfig: $freeformConfig")
    }

    fun measureSize() {
        val shortSide = min(defaultDisplayWidth, defaultDisplayHeight)
        val longSide = max(defaultDisplayWidth, defaultDisplayHeight)
        freeformConfig.apply {
            // Always use the portrait shape. Rotation of the device shrinks this window instead
            // of reflowing the app into a landscape window.
            width = (shortSide * WINDOW_WIDTH_FRACTION).roundToInt()
            height = (longSide * WINDOW_HEIGHT_FRACTION).roundToInt()
        }
        fitFreeformWindowToScreen()
        dlog(TAG, "measureSize: width=${freeformConfig.width} height=${freeformConfig.height}")
        updateHangUpSize()
    }

    private fun controlStripHeight(): Int = if (::topControlsView.isInitialized &&
        ::bottomControlsView.isInitialized) {
        max(
            topControlsView.height + bottomControlsView.height,
            CONTROL_STRIP_TOTAL_DP.dpToPx(context).roundToInt()
        )
    } else {
        CONTROL_STRIP_TOTAL_DP.dpToPx(context).roundToInt()
    }

    /**
     * Size the window for the orientation the app requested. A portrait request uses the screen's
     * short side for width and its long side for height, and a landscape request uses the long
     * side for width and the short side for height, so the window keeps the same shape in both
     * orientations. Computing this from the screen (instead of swapping the current size) keeps
     * repeated orientation changes from shrinking the window.
     */
    fun applyNaturalSize(portrait: Boolean) {
        val shortSide = min(defaultDisplayWidth, defaultDisplayHeight)
        val longSide = max(defaultDisplayWidth, defaultDisplayHeight)
        if (portrait) {
            freeformConfig.width = (shortSide * WINDOW_WIDTH_FRACTION).roundToInt()
            freeformConfig.height = (longSide * WINDOW_HEIGHT_FRACTION).roundToInt()
        } else {
            freeformConfig.width = (longSide * WINDOW_WIDTH_FRACTION).roundToInt()
            freeformConfig.height = (shortSide * WINDOW_HEIGHT_FRACTION).roundToInt()
        }
        dlog(TAG, "applyNaturalSize: portrait=$portrait ${freeformConfig.width}x${freeformConfig.height}")
    }

    /**
     * Keep the window reachable when an app requests the other orientation while the fixed-size
     * window would not fit on the current screen. The floating control strips are not part of
     * [freeformConfig], so subtract them from the available height.
     */
    fun fitFreeformWindowToScreen() {
        val strips = controlStripHeight()
        val margin = SAFE_AREA_MARGIN_DP.dpToPx(context).roundToInt()
        val maxWidth = (defaultDisplayWidth - 2 * margin).coerceAtLeast(1)
        val maxHeight = (defaultDisplayHeight - strips - 2 * margin).coerceAtLeast(1)
        if (freeformConfig.width <= maxWidth && freeformConfig.height <= maxHeight) return
        val fit = min(
            maxWidth.toFloat() / freeformConfig.width,
            maxHeight.toFloat() / freeformConfig.height
        )
        freeformConfig.width = (freeformConfig.width * fit).roundToInt()
        freeformConfig.height = (freeformConfig.height * fit).roundToInt()
        dlog(TAG, "fitFreeformWindowToScreen: ${freeformConfig.width}x${freeformConfig.height}")
    }

    /**
     * Move the host window only as far as needed so the complete window, including the top and
     * bottom control strips, stays on screen. The window is addressed by its center, so the
     * comparison is done against the best-effort layout size rather than the window params.
     */
    fun ensureFreeformInSafeArea() {
        if (freeformConfig.width <= 0 || freeformConfig.height <= 0) return
        val margin = SAFE_AREA_MARGIN_DP.dpToPx(context).roundToInt()
        val layoutWidth = freeformConfig.width
        val layoutHeight = freeformConfig.height + controlStripHeight()

        val left = (defaultDisplayWidth - layoutWidth) / 2 + windowParams.x
        val maxLeft = (defaultDisplayWidth - layoutWidth - margin).coerceAtLeast(margin)
        windowParams.x += left.coerceIn(margin, maxLeft) - left

        val top = (defaultDisplayHeight - layoutHeight) / 2 + windowParams.y
        val maxTop = (defaultDisplayHeight - layoutHeight - margin).coerceAtLeast(margin)
        windowParams.y += top.coerceIn(margin, maxTop) - top
        dlog(TAG, "ensureFreeformInSafeArea: (${windowParams.x},${windowParams.y})")
        runCatching {
            windowManager.updateViewLayout(freeformLayout, windowParams)
        }.onFailure { Log.e(TAG, "ensureFreeformInSafeArea update failed", it) }
    }

    /**
     * Size of the live miniature window. It keeps the freeform window's aspect ratio so the app
     * content is not distorted, and is capped at [MINIMIZED_MAX_SCREEN_FRACTION] of the screen.
     */
    fun updateHangUpSize() {
        val maxWidth = (defaultDisplayWidth * MINIMIZED_MAX_SCREEN_FRACTION).roundToInt()
        val maxHeight = (defaultDisplayHeight * MINIMIZED_MAX_SCREEN_FRACTION).roundToInt()
        if (freeformConfig.width <= 0 || freeformConfig.height <= 0) return
        val ratio = min(
            maxWidth / freeformConfig.width.toFloat(),
            maxHeight / freeformConfig.height.toFloat()
        ).coerceAtMost(1f)
        freeformConfig.hangUpWidth = max(1, (freeformConfig.width * ratio).roundToInt())
        freeformConfig.hangUpHeight = max(1, (freeformConfig.height * ratio).roundToInt())
        dlog(TAG, "updateHangUpSize: ${freeformConfig.hangUpWidth}x${freeformConfig.hangUpHeight}")
    }

    fun measureScale() {
        freeformConfig.apply {
            val widthScale = min(defaultDisplayWidth, defaultDisplayHeight) * 1.0f / min(width, height)
            val heightScale = max(defaultDisplayWidth, defaultDisplayHeight) * 1.0f / max(width, height)
            scale = min(widthScale, heightScale)
            freeformWidth = (width * scale).roundToInt()
            freeformHeight = (height * scale).roundToInt()
            dlog(TAG, "measureScale: $scale freeformWidth=$freeformWidth freeformHeight=$freeformHeight")
        }
    }

    /**
     * Recompute only the touch mapping after the host window was shrunk for a device rotation.
     * The virtual display keeps its existing size, so the app receives no configuration change.
     */
    fun updateScaleForHostSize() {
        if (freeformConfig.width <= 0 || freeformConfig.height <= 0) return
        val widthScale = freeformConfig.freeformWidth.toFloat() / freeformConfig.width
        val heightScale = freeformConfig.freeformHeight.toFloat() / freeformConfig.height
        freeformConfig.scale = (widthScale + heightScale) / 2f
        dlog(TAG, "updateScaleForHostSize: scale=${freeformConfig.scale}")
    }

    /**
     * Called in system handler
     */
    @SuppressLint("WrongConstant")
    private fun addFreeformView(): Boolean {
        dlog(TAG, "addFreeformView")
        val tmpFreeformLayout = resourceHolder.getLayout(FREEFORM_LAYOUT) ?: return false
        freeformLayout = tmpFreeformLayout
        freeformRootView = resourceHolder.getLayoutChildViewByTag<FrameLayout>(freeformLayout, "freeform_root") ?: return false
        topControlsView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "topControlsView") ?: return false
        bottomControlsView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "bottomControlsView") ?: return false
        val moveHandleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "moveHandleView") ?: return false
        moveHandleView.setOnTouchListener(MoveTouchListener(this))
        val maximizeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "maximizeView") ?: return false
        val minimizeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "minimizeView") ?: return false
        val iconifyView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "iconifyView") ?: return false
        val closeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "closeView") ?: return false
        val backView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "backView") ?: return false
        iconView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "iconView") ?: return false
        minimizedCloseView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedCloseView") ?: return false
        contentBackground = freeformRootView.background
        runCatching {
            context.packageManager.getApplicationIcon(appConfig.packageName)
        }.onSuccess { iconView.setImageDrawable(it) }
            .onFailure { Log.w(TAG, "could not load app icon for ${appConfig.packageName}", it) }
        val iconGestureDetector = GestureDetector(context, IconifiedGestureListener(this))
        iconView.setOnTouchListener { _, event ->
            runCatching { iconGestureDetector.onTouchEvent(event) }
                .onFailure { Log.e(TAG, "icon gesture failed", it) }
            true
        }
        closeView.setOnClickListener(CloseClickListener(this))
        minimizedCloseView.setOnClickListener(CloseClickListener(this))
        if (appConfig.packageName == SIDEBAR_PACKAGE && appConfig.activityName == ALL_APP_ACTIVITY) {
            // The sidebar's all-apps window is the app drawer itself: only closing it makes sense.
            maximizeView.visibility = View.GONE
            minimizeView.visibility = View.GONE
            iconifyView.visibility = View.GONE
            backView.visibility = View.GONE
        } else {
            maximizeView.setOnClickListener(MaximizeClickListener(this))
            minimizeView.setOnClickListener(MinimizeClickListener(this))
            iconifyView.setOnClickListener(IconifyClickListener(this))
            backView.setOnClickListener(BackClickListener(this))
        }

        freeformView = FreeformTextureView(context).apply {
            setOnTouchListener(this@FreeformWindow)
            surfaceTextureListener = this@FreeformWindow
        }
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
        }
        // The XML icon/close overlays must stay above the app texture.
        freeformRootView.addView(
            freeformView,
            0,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        windowParams.apply {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            format = PixelFormat.RGBA_8888
            windowAnimations = android.R.style.Animation_Dialog
        }
        runCatching {
            windowManager.addView(freeformLayout, windowParams)
            SystemServiceHolder.windowManager.watchRotation(rotationWatcher, Display.DEFAULT_DISPLAY)
            registerSecureContentListener()
        }.onFailure {
            Log.e(TAG, "addView failed: $it")
            return false
        }
        return true
    }

    /**
     * Minimize the window to a live, scaled-down copy of itself, or restore it.
     * Called in system handler.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun handleHangUp() {
        Log.i(TAG, "handleHangUp isHangUp=${freeformConfig.isHangUp}")
        if (freeformConfig.isHangUp) {
            // Remember where the miniature was left so it can be dropped back there next time.
            freeformConfig.apply {
                inHangUpX = windowParams.x
                inHangUpY = windowParams.y
            }
            windowParams.apply {
                x = freeformConfig.notInHangUpX
                y = freeformConfig.notInHangUpY
                width = WindowManager.LayoutParams.WRAP_CONTENT
                height = WindowManager.LayoutParams.WRAP_CONTENT
                flags = flags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            }
            freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
                width = freeformConfig.width
                height = freeformConfig.height
            }
            freeformRootView.requestLayout()
            topControlsView.visibility = View.VISIBLE
            bottomControlsView.visibility = View.VISIBLE
            minimizedCloseView.visibility = View.GONE
            freeformConfig.isHangUp = false
            freeformView.setOnTouchListener(this)
            Log.i(TAG, "restore: ${freeformConfig.width}x${freeformConfig.height} at (${windowParams.x},${windowParams.y})")
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "restore from minimized failed", it) }
            // A rotation may have happened while minimized, so make sure the restored window is
            // still reachable on the current screen.
            makeSureFreeformInScreen()
        } else {
            freeformConfig.apply {
                notInHangUpX = windowParams.x
                notInHangUpY = windowParams.y
            }
            topControlsView.visibility = View.GONE
            bottomControlsView.visibility = View.GONE
            freeformConfig.isHangUp = true
            toHangUp()
            val gestureDetector = GestureDetector(context, hangUpGestureListener)
            freeformView.setOnTouchListener { _, event ->
                runCatching {
                    gestureDetector.onTouchEvent(event)
                    if (event.action == MotionEvent.ACTION_UP) makeSureFreeformInScreen()
                }.onFailure { Log.e(TAG, "minimized gesture failed", it) }
                true
            }
        }
    }

    /**
     * Shrink the window to its miniature size and dock it in the top-right corner (or wherever it
     * was dragged before). The TextureView keeps rendering the live app content.
     * Called in system handler.
     */
    fun toHangUp() {
        updateHangUpSize()
        val hangUpWidth = freeformConfig.hangUpWidth
        val hangUpHeight = freeformConfig.hangUpHeight
        val margin = MINIMIZED_EDGE_MARGIN_DP.dpToPx(context).roundToInt()
        val verticalMargin = MINIMIZED_VERTICAL_MARGIN_DP.dpToPx(context).roundToInt()
        // Window gravity is CENTER, so (0, 0) is the middle of the screen: a positive x moves
        // right and a negative y moves up.
        val defaultX = defaultDisplayWidth / 2 - hangUpWidth / 2 - margin
        val defaultY = -(defaultDisplayHeight / 2 - hangUpHeight / 2) + statusBarHeight() + verticalMargin
        windowParams.apply {
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            x = if (freeformConfig.inHangUpX != NO_HANG_UP_POSITION) freeformConfig.inHangUpX
                else defaultX
            y = if (freeformConfig.inHangUpY != NO_HANG_UP_POSITION) freeformConfig.inHangUpY
                else defaultY
            // A minimized window is a preview, it must not take IME focus.
            flags = flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
        }
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = hangUpWidth
            height = hangUpHeight
        }
        freeformRootView.requestLayout()
        clampHangUpPosition()
        freeformConfig.apply {
            inHangUpX = windowParams.x
            inHangUpY = windowParams.y
        }
        minimizedCloseView.visibility = View.VISIBLE
        minimizedCloseView.bringToFront()
        Log.i(TAG, "minimize: ${hangUpWidth}x${hangUpHeight} at (${windowParams.x},${windowParams.y})")
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "minimize: updateViewLayout failed", it) }
    }

    /** Keep the miniature fully on screen (and below the status bar) after a drag or rotation. */
    fun clampHangUpPosition() {
        val margin = MINIMIZED_EDGE_MARGIN_DP.dpToPx(context).roundToInt()
        val verticalMargin = MINIMIZED_VERTICAL_MARGIN_DP.dpToPx(context).roundToInt()
        val maxX = max(0, defaultDisplayWidth / 2 - freeformConfig.hangUpWidth / 2 - margin)
        val minY = -(defaultDisplayHeight / 2 - freeformConfig.hangUpHeight / 2) +
                statusBarHeight() + verticalMargin
        val maxY = max(minY, defaultDisplayHeight / 2 - freeformConfig.hangUpHeight / 2 - verticalMargin)
        windowParams.x = windowParams.x.coerceIn(-maxX, maxX)
        windowParams.y = windowParams.y.coerceIn(minY, maxY)
    }

    /** Height of the status bar, so the miniature is not hidden under it. */
    @SuppressLint("DiscouragedApi")
    private fun statusBarHeight(): Int = runCatching {
        val resources = context.resources
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) resources.getDimensionPixelSize(id) else 0
    }.getOrDefault(0)

    /** Move the miniature while it is being dragged. Called in system handler. */
    fun moveHangUpTo(x: Int, y: Int) {
        windowParams.x = x
        windowParams.y = y
        clampHangUpPosition()
        freeformConfig.apply {
            inHangUpX = windowParams.x
            inHangUpY = windowParams.y
        }
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "move minimized window failed", it) }
    }

    private fun iconifiedSize(): Int =
        max(1, ICON_SIZE_DP.dpToPx(context).roundToInt())

    /**
     * Minimize the whole window down to a single floating app icon. Unlike the live miniature,
     * this leaves only a tappable badge on screen; tapping it restores the window.
     * Called in system handler.
     */
    fun handleIconify() {
        if (freeformConfig.isHangUp) return
        if (freeformConfig.isIconified) {
            restoreFromIcon()
            return
        }
        freeformConfig.apply {
            notInIconX = windowParams.x
            notInIconY = windowParams.y
            isIconified = true
        }
        topControlsView.visibility = View.GONE
        bottomControlsView.visibility = View.GONE
        minimizedCloseView.visibility = View.GONE
        // Keep the TextureView attached and its surface alive: hiding it would release the
        // SurfaceTexture that backs the virtual display, and restoring would show a black window.
        freeformView.alpha = 0f
        iconView.visibility = View.VISIBLE
        // The icon must not sit on the dark rounded content frame.
        freeformRootView.background = null
        freeformRootView.clipToOutline = false
        val size = iconifiedSize()
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = size
            height = size
        }
        freeformRootView.requestLayout()
        val margin = ICON_EDGE_MARGIN_DP.dpToPx(context).roundToInt()
        val defaultX = defaultDisplayWidth / 2 - size / 2 - margin
        val defaultY = -(defaultDisplayHeight / 2 - size / 2) + statusBarHeight() + margin
        windowParams.apply {
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            x = if (freeformConfig.inIconX != NO_HANG_UP_POSITION) freeformConfig.inIconX
                else defaultX
            y = if (freeformConfig.inIconY != NO_HANG_UP_POSITION) freeformConfig.inIconY
                else defaultY
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        clampIconifiedPosition()
        freeformConfig.apply {
            inIconX = windowParams.x
            inIconY = windowParams.y
        }
        Log.i(TAG, "iconify: ${size}x$size at (${windowParams.x},${windowParams.y})")
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "iconify update failed", it) }
    }

    /** Restore the full window from its floating app icon. Called in system handler. */
    fun restoreFromIcon() {
        freeformConfig.apply {
            inIconX = windowParams.x
            inIconY = windowParams.y
            isIconified = false
        }
        iconView.visibility = View.GONE
        freeformView.alpha = 1f
        freeformRootView.background = contentBackground
        freeformRootView.clipToOutline = true
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
        }
        freeformRootView.requestLayout()
        topControlsView.visibility = View.VISIBLE
        bottomControlsView.visibility = View.VISIBLE
        minimizedCloseView.visibility = View.GONE
        windowParams.apply {
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            x = freeformConfig.notInIconX
            y = freeformConfig.notInIconY
            flags = flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        }
        freeformView.setOnTouchListener(this)
        Log.i(TAG, "restore icon: ${freeformConfig.width}x${freeformConfig.height} " +
                "at (${windowParams.x},${windowParams.y})")
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "restore from icon failed", it) }
        makeSureFreeformInScreen()
    }

    /** Keep the floating app icon fully on screen after a drag or rotation. */
    fun clampIconifiedPosition() {
        val size = iconifiedSize()
        val margin = ICON_EDGE_MARGIN_DP.dpToPx(context).roundToInt()
        val maxX = max(0, defaultDisplayWidth / 2 - size / 2 - margin)
        val minY = -(defaultDisplayHeight / 2 - size / 2) + statusBarHeight() + margin
        val maxY = max(minY, defaultDisplayHeight / 2 - size / 2 - margin)
        windowParams.x = windowParams.x.coerceIn(-maxX, maxX)
        windowParams.y = windowParams.y.coerceIn(minY, maxY)
    }

    /** Drag the floating app icon. Called in system handler. */
    fun moveIconTo(x: Int, y: Int) {
        windowParams.x = x
        windowParams.y = y
        clampIconifiedPosition()
        freeformConfig.apply {
            inIconX = windowParams.x
            inIconY = windowParams.y
        }
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "move icon failed", it) }
    }

    /**
     * Called in uiHandler
     */
    fun makeSureFreeformInScreen() {
        if (freeformConfig.isIconified) {
            clampIconifiedPosition()
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "clamp iconified window failed", it) }
            return
        }
        if (freeformConfig.isHangUp) {
            clampHangUpPosition()
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "clamp minimized window failed", it) }
            return
        }
        val maxWidth = defaultDisplayWidth
        val maxHeight = (defaultDisplayHeight * 0.9).roundToInt()
        val layoutParams = freeformRootView.layoutParams
        if (layoutParams.width > maxWidth || layoutParams.height > maxHeight) {
            freeformRootView.layoutParams = layoutParams.apply {
                // Clamp the requested size, not the still-miniature measured size, which has not
                // been laid out yet when restoring from the minimized state.
                width = min(layoutParams.width, maxWidth)
                height = min(layoutParams.height, maxHeight)
            }
            freeformConfig.width = freeformRootView.layoutParams.width
            freeformConfig.height = freeformRootView.layoutParams.height
            freeformRootView.requestLayout()
        }
        if (windowParams.x < -(defaultDisplayWidth / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.x, -(defaultDisplayWidth / 2), 300, true, this)
        else if (windowParams.x > (defaultDisplayWidth / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.x, (defaultDisplayWidth / 2), 300, true, this)
        if (windowParams.y < -(defaultDisplayHeight / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.y, -(defaultDisplayHeight / 2), 300, false, this)
        else if (windowParams.y > (defaultDisplayHeight / 2)) FreeformAnimation.moveInScreenAnimator(windowParams.y, (defaultDisplayHeight / 2), 300, false, this)
    }

    fun resizeFreeformDisplay() {
        workerHandler.post {
            runCatching {
                YSFreeformServiceHolder.resizeFreeform(
                    this@FreeformWindow,
                    freeformConfig.freeformWidth,
                    freeformConfig.freeformHeight,
                    freeformConfig.densityDpi
                )
                freeformView.surfaceTexture?.setDefaultBufferSize(
                    freeformConfig.freeformWidth,
                    freeformConfig.freeformHeight
                )
            }.onFailure { Log.e(TAG, "resizeFreeformDisplay failed", it) }
        }
    }

    /**
     * Change freeform orientation
     * Called in system handler
     */
    fun changeOrientation() {
        if (freeformConfig.isIconified) {
            clampIconifiedPosition()
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "changeOrientation: update icon failed", it) }
            return
        }
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = if (freeformConfig.isHangUp) freeformConfig.hangUpWidth else freeformConfig.width
            height = if (freeformConfig.isHangUp) freeformConfig.hangUpHeight else freeformConfig.height
        }
        freeformRootView.requestLayout()
        if (freeformConfig.isHangUp) {
            clampHangUpPosition()
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "changeOrientation: update minimized failed", it) }
        }
    }

    fun getFreeformId(): String {
        return "${appConfig.packageName},${appConfig.activityName},${appConfig.userId}"
    }

    /**
     * Runs [action] on the thread that owns this window's views.
     */
    @Suppress("UNUSED_EXPRESSION")
    fun postOnHandler(action: FreeformWindow.() -> Unit) {
        handler.post {
            // Uncaught exceptions on the system handler kill system_server; keep them in the log.
            runCatching { action() }
                .onFailure { Log.e(TAG, "posted window action failed", it) }
        }
    }

    /**
     * Runs [action] off the window handler, for calls that can block. See [workerThread].
     */
    @Suppress("UNUSED_EXPRESSION")
    fun postOnWorkerHandler(action: FreeformWindow.() -> Unit) {
        workerHandler.post {
            runCatching { action() }
                .onFailure { Log.e(TAG, "posted worker action failed", it) }
        }
    }

    fun close() {
        dlog(TAG, "close()")
        // Remove the task and tear the window down together. The worker thread is required for
        // removeTask(); the display is released only after the task is really gone, otherwise the
        // dying task is reparented to the main display and flashes fullscreen for a frame.
        workerHandler.post {
            runCatching {
                destroy("window.close()", shouldRemoveTask = true)
            }.onFailure { exception ->
                Log.e(TAG, "close failed", exception)
                destroy("window.close() fallback")
            }
        }
    }

    fun removeView(runDestroy: Boolean = true) {
        if (!viewRemoved.compareAndSet(false, true)) return
        dlog(TAG, "removeView($runDestroy)")
        handler.removeCallbacks(destroyRunnable)
        handler.post {
            runCatching {
                windowManager.removeViewImmediate(freeformLayout)
                dlog(TAG, "removeView success")
            }.onFailure { exception ->
                Log.e(TAG, "removeView failed $exception")
            }
        }
        // wait for onTaskRemoved(), but take it into our own hands in case its never triggered.
        if (runDestroy)
            handler.postDelayed(destroyRunnable, WINDOW_DESTROY_WAIT_MS)
    }

    /**
     * Hide the floating frame without detaching it. The TextureView keeps consuming frames from
     * the virtual display while the task is removed, so the app's close transition can finish
     * normally and the display never has to be pulled out from under a live task.
     */
    private fun hideView() {
        handler.post {
            runCatching {
                freeformLayout.alpha = 0f
                windowParams.flags = windowParams.flags or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                windowManager.updateViewLayout(freeformLayout, windowParams)
            }.onFailure { Log.e(TAG, "hideView failed", it) }
        }
    }

    /** The task is already gone; drop the display and the overlay now. */
    fun onTaskRemoved(removedTaskId: Int) {
        val listenerTaskId = freeformTaskStackListener?.taskId ?: -1
        if (removedTaskId != listenerTaskId) return
        Log.i(TAG, "onTaskRemoved ${getFreeformId()} taskId=$removedTaskId")
        if (destroyed.get()) {
            releaseDisplay("onTaskRemoved")
        } else {
            destroy("onTaskRemoved", shouldRemoveTask = false)
        }
    }

    /**
     * Tear down the display only after the task has left it. Releasing a display that still owns
     * a task makes the system reparent that task to the main display for a frame, which is the
     * fullscreen flash seen when closing from the launcher or replacing the sidebar app drawer.
     */
    private fun releaseDisplay(callReason: String, delay: Boolean = false) {
        if (!displayReleased.compareAndSet(false, true)) return
        Log.i(TAG, "releaseDisplay ${getFreeformId()}, displayId=$displayId reason: $callReason")
        handler.removeCallbacks(taskRemovalTimeout)
        runCatching {
            SystemServiceHolder.activityTaskManager.unregisterTaskStackListener(freeformTaskStackListener)
        }.onFailure { Log.e(TAG, "unregisterTaskStackListener failed", it) }
        runCatching {
            SystemServiceHolder.windowManager.removeRotationWatcher(rotationWatcher)
        }.onFailure { Log.e(TAG, "removeRotationWatcher failed", it) }
        runCatching { unregisterSecureContentListener() }
        workerHandler.removeCallbacks(releaseDisplayRunnable)
        workerHandler.postDelayed(releaseDisplayRunnable,
            if (delay) DISPLAY_RELEASE_DELAY_MS else 0)
    }

    fun destroy(
        callReason: String,
        shouldRemoveTask: Boolean = false,
        delayDisplayRelease: Boolean = false,
    ) {
        // onTaskRemoved can arrive twice (once for the task and once while the display goes away),
        // and the fallback destroyRunnable may race it. Unregistering the listener does not cancel
        // callbacks that are already posted, so make the teardown itself idempotent.
        if (!destroyed.compareAndSet(false, true)) return
        Log.i(TAG, "destroy ${getFreeformId()}, displayId=$displayId callReason: $callReason")
        handler.removeCallbacks(destroyRunnable)
        runCatching { FreeformWindowManager.removeWindow(this) }
            .onFailure { Log.e(TAG, "removeWindow failed", it) }
        val taskId = freeformTaskStackListener?.taskId ?: -1
        if (shouldRemoveTask) {
            // Hide our frame immediately so the closing app is never visible. The task itself
            // stays on the virtual display until the task manager removes it.
            hideView()
            if (taskId != -1) {
                Log.i(TAG, "destroy: remove taskId $taskId")
                workerHandler.post {
                    runCatching { SystemServiceHolder.activityTaskManager.removeTask(taskId) }
                        .onFailure { error ->
                            Log.e(TAG, "removeTask failed", error)
                            releaseDisplay("removeTask failed")
                        }
                }
                handler.postDelayed(taskRemovalTimeout, TASK_REMOVAL_TIMEOUT_MS)
            } else {
                releaseDisplay(callReason)
            }
        } else {
            releaseDisplay(callReason, delayDisplayRelease)
        }
    }
}
