package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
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
import com.android.server.LocalServices
import com.android.server.ServiceThread
import com.android.server.wm.WindowManagerInternal
import com.ys.freeform.IYSFreeformDisplayCallback
import com.ys.freeform.server.util.Debug.dlog
import com.ys.freeform.server.YSFreeformServiceHolder
import com.ys.freeform.server.SystemServiceHolder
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
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val windowManagerInt = LocalServices.getService(WindowManagerInternal::class.java)
    val windowParams = WindowManager.LayoutParams()
    private val resourceHolder = RemoteResourceHolder(context, FREEFORM_PACKAGE)
    lateinit var freeformLayout: ViewGroup
    lateinit var freeformRootView: ViewGroup
    lateinit var freeformView: TextureView
    private lateinit var topControlsView: View
    private lateinit var bottomControlsView: View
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
                    measureSize()
                    changeOrientation()
                    if (freeformConfig.isHangUp) toHangUp()
                    else makeSureFreeformInScreen()
                    measureScale()
                    resizeFreeformDisplay()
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
        private const val SIDEBAR_PACKAGE = "com.ys.sidebar"
        private const val ALL_APP_ACTIVITY = "com.ys.sidebar.ui.all_app.AllAppActivity"
        // The minimized window is a live, scaled-down copy of the real window. Cap it at about a
        // third of the screen and inset it slightly from the edge it is docked to.
        private const val MINIMIZED_MAX_SCREEN_FRACTION = 0.32f
        private const val MINIMIZED_EDGE_MARGIN_DP = 16
        private const val MINIMIZED_VERTICAL_MARGIN_DP = 8
        // The window keeps the screen's width and uses a slightly shorter height.
        private const val WINDOW_WIDTH_FRACTION = 0.6f
        private const val WINDOW_HEIGHT_FRACTION = 0.53f
        // Total height of the floating control strips above and below the content (2 x 32dp in
        // dimens.xml). Used as a fallback when the controls are hidden and have no measured height.
        private const val CONTROL_STRIP_TOTAL_DP = 64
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
        freeformConfig.apply {
            width = (defaultDisplayWidth * WINDOW_WIDTH_FRACTION).roundToInt()
            height = (defaultDisplayHeight * WINDOW_HEIGHT_FRACTION).roundToInt()
            dlog(TAG, "measureSize: width=$width height=$height")
        }
        updateHangUpSize()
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
        val strips = max(
            topControlsView.height + bottomControlsView.height,
            CONTROL_STRIP_TOTAL_DP.dpToPx(context).roundToInt()
        )
        val maxWidth = defaultDisplayWidth
        val maxHeight = (defaultDisplayHeight - strips).coerceAtLeast(1)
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
        val closeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "closeView") ?: return false
        val backView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "backView") ?: return false
        closeView.setOnClickListener(CloseClickListener(this))
        if (appConfig.packageName == SIDEBAR_PACKAGE && appConfig.activityName == ALL_APP_ACTIVITY) {
            // The sidebar's all-apps window is the app drawer itself: only closing it makes sense.
            maximizeView.visibility = View.GONE
            minimizeView.visibility = View.GONE
            backView.visibility = View.GONE
        } else {
            maximizeView.setOnClickListener(MaximizeClickListener(this))
            minimizeView.setOnClickListener(MinimizeClickListener(this))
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
        freeformRootView.addView(freeformView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) 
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

    /**
     * Called in uiHandler
     */
    fun makeSureFreeformInScreen() {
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
        // Remove the task and tear the window down together. Waiting for onTaskRemoved() kept the
        // empty frame on screen for up to WINDOW_DESTROY_WAIT_MS after the app had already gone.
        // The worker thread is required for removeTask(); releaseDisplayRunnable then drops the
        // view on the window handler as soon as the task is gone.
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
        runCatching {
            SystemServiceHolder.activityTaskManager.unregisterTaskStackListener(freeformTaskStackListener)
        }.onFailure { Log.e(TAG, "unregisterTaskStackListener failed", it) }
        runCatching {
            SystemServiceHolder.windowManager.removeRotationWatcher(rotationWatcher)
        }.onFailure { Log.e(TAG, "removeRotationWatcher failed", it) }
        runCatching { FreeformWindowManager.removeWindow(this) }
            .onFailure { Log.e(TAG, "removeWindow failed", it) }
        runCatching { unregisterSecureContentListener() }
        // A task moving to another display still hangs from this display's hierarchy until the
        // transition finishes, so let that settle before pulling the display out from under it.
        workerHandler.removeCallbacks(releaseDisplayRunnable)
        workerHandler.postDelayed(releaseDisplayRunnable,
            if (delayDisplayRelease) DISPLAY_RELEASE_DELAY_MS else 0)
        val listener = freeformTaskStackListener
        if (listener != null) {
            val taskId = listener.taskId
            if (taskId != -1 && shouldRemoveTask) {
                Log.i(TAG, "destroy: remove taskId $taskId again")
                runCatching { SystemServiceHolder.activityTaskManager.removeTask(taskId) }
            }
        }
    }
}
