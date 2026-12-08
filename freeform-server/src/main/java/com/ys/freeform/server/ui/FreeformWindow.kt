package com.ys.freeform.server.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Process
import android.util.Log
import android.view.Display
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
import com.ys.freeform.server.util.dpToPx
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
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val windowManagerInt = LocalServices.getService(WindowManagerInternal::class.java)
    val windowParams = WindowManager.LayoutParams()
    private val resourceHolder = RemoteResourceHolder(context, FREEFORM_PACKAGE)
    lateinit var freeformLayout: ViewGroup
    lateinit var freeformRootView: ViewGroup
    lateinit var freeformView: TextureView
    private lateinit var topBarView: View
    private lateinit var bottomBarView: View
    private lateinit var minimizedIconContainer: View
    private lateinit var minimizedIconImage: ImageView
    var displayId = Display.INVALID_DISPLAY
    var defaultDisplayWidth = context.resources.displayMetrics.widthPixels
    var defaultDisplayHeight = context.resources.displayMetrics.heightPixels
    var defaultDisplayRotation = context.display?.rotation ?: Surface.ROTATION_0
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
        runCatching { workerHandler.looper?.quitSafely() }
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
                    defaultDisplayRotation = context.display?.rotation ?: Surface.ROTATION_0
                    measureSize()
                    changeOrientation()
                    if (freeformConfig.isHangUp) toMinimizedIcon()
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
        private const val MINIMIZED_CONTAINER_WIDTH_DP = 88
        private const val MINIMIZED_CONTAINER_HEIGHT_DP = 72
        private const val MINIMIZED_PEEK_OFFSET_DP = 24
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
            ) { _, method, args ->
                if (method.name == "onDisplayHasSecureWindowOnScreenChanged" && args != null) {
                    val changedDisplayId = args[0] as Int
                    val hasSecureWindowOnScreen = args[1] as Boolean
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
        }.onFailure {
            Log.w(TAG, "secure-content listener unavailable on this framework: $it")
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
            Log.w(TAG, "registerDisplaySecureContentListener unavailable: $it")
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
            Log.w(TAG, "unregisterDisplaySecureContentListener unavailable: $it")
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
        val isPortrait = defaultDisplayRotation == Surface.ROTATION_0 ||
                defaultDisplayRotation == Surface.ROTATION_180
        freeformConfig.apply {
            height = (defaultDisplayHeight * (if (isPortrait) 0.4 else 0.7)).roundToInt()
            width = if (isPortrait) {
                (defaultDisplayWidth * 0.7).roundToInt()
            } else {
                // preserving the aspect ratio
                defaultDisplayHeight * defaultDisplayHeight / defaultDisplayWidth
            }
            dlog(TAG, "measureSize: isPortrait=$isPortrait width=$width height=$height")
        }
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
        topBarView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "topBarView") ?: return false
        bottomBarView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "bottomBarView") ?: return false
        minimizedIconContainer = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedIconContainer") ?: return false
        minimizedIconImage = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedIconImage") ?: return false
        val middleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "middleView") ?: return false
        val moveTouchListener = MoveTouchListener(this)
        topBarView.setOnTouchListener(moveTouchListener)
        middleView.setOnTouchListener(moveTouchListener)
        val leftView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "leftView") ?: return false
        val rightView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "rightView") ?: return false
        val leftScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "leftScaleView") ?: return false
        val rightScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "rightScaleView") ?: return false
        leftView.setOnClickListener(LeftViewClickListener(this))
        if (!(appConfig.packageName == SIDEBAR_PACKAGE && appConfig.activityName == ALL_APP_ACTIVITY)) {
            // Sidebar all apps activity should not be fullscreen and not allowed to be minimized.
            leftView.setOnLongClickListener(LeftViewLongClickListener(this))
            rightView.setOnLongClickListener(RightViewLongClickListener(this))
            rightView.setOnClickListener(RightViewClickListener(this))
        }
        leftScaleView.setOnTouchListener(ScaleTouchListener(this, false))
        rightScaleView.setOnTouchListener(ScaleTouchListener(this))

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
     * Called in system handler
     */
    @SuppressLint("ClickableViewAccessibility")
    fun handleHangUp() {
        dlog(TAG, "handleHangUp isHangUp=${freeformConfig.isHangUp}")
        if (freeformConfig.isHangUp) {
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
            windowManager.updateViewLayout(freeformLayout, windowParams)
            minimizedIconContainer.setOnTouchListener(null)
            minimizedIconContainer.visibility = View.GONE
            freeformRootView.visibility = View.VISIBLE
            topBarView.visibility = View.VISIBLE
            bottomBarView.visibility = View.VISIBLE
            freeformConfig.isHangUp = false
            freeformView.setOnTouchListener(this)
        } else {
            freeformConfig.apply {
                notInHangUpX = windowParams.x
                notInHangUpY = windowParams.y
            }
            topBarView.visibility = View.GONE
            bottomBarView.visibility = View.GONE
            freeformRootView.visibility = View.GONE
            minimizedIconContainer.visibility = View.VISIBLE
            minimizedIconContainer.setOnTouchListener(MinimizedIconTouchListener(this))
            windowParams.flags = windowParams.flags xor WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            freeformConfig.isHangUp = true
            toMinimizedIcon()
        }
    }

    /**
     * Called in system handler
     */
    fun toMinimizedIcon() {
        val appIcon =
            runCatching { context.packageManager.getApplicationIcon(appConfig.packageName) }
            .getOrElse { err ->
                Log.e(TAG, "failed to load app icon: $err")
                context.packageManager.defaultActivityIcon
            }
        val containerWidth = MINIMIZED_CONTAINER_WIDTH_DP.dpToPx(context).roundToInt()
        val containerHeight = MINIMIZED_CONTAINER_HEIGHT_DP.dpToPx(context).roundToInt()
        val peekOffset = MINIMIZED_PEEK_OFFSET_DP.dpToPx(context).roundToInt()
        minimizedIconImage.setImageDrawable(appIcon)
        windowParams.apply {
            width = containerWidth
            height = containerHeight
            x = if (freeformConfig.inHangUpX != -1) freeformConfig.inHangUpX
                else defaultDisplayWidth / 2 - containerWidth / 2 + peekOffset
            y = if (freeformConfig.inHangUpY != -1) freeformConfig.inHangUpY
                else (-defaultDisplayHeight / 2 * 0.7).roundToInt()
        }
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "$it") }
    }

    /**
     * Called in uiHandler
     */
    fun makeSureFreeformInScreen() {
        if (freeformConfig.isHangUp) return
        val maxWidth = defaultDisplayWidth
        val maxHeight = (defaultDisplayHeight * 0.9).roundToInt()
        if (freeformRootView.layoutParams.width > maxWidth || freeformRootView.layoutParams.height > maxHeight) {
            freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
                width = min(freeformRootView.width, maxWidth)
                height = min(freeformRootView.height, maxHeight)
            }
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
        if (freeformConfig.isHangUp) return
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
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
        workerHandler.post {
            runCatching {
                SystemServiceHolder.activityTaskManager.removeTask(freeformTaskStackListener!!.taskId)
                handler.removeCallbacks(destroyRunnable)
                handler.postDelayed(destroyRunnable, WINDOW_DESTROY_WAIT_MS)
            }.onFailure { exception ->
                Log.e(TAG, "removeTask failed: ", exception)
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
        Log.i(TAG, "destroy ${getFreeformId()}, displayId=$displayId callReason: $callReason")
        handler.removeCallbacks(destroyRunnable)
        runCatching {
            SystemServiceHolder.activityTaskManager.unregisterTaskStackListener(freeformTaskStackListener)
        }.onFailure { Log.e(TAG, "unregisterTaskStackListener failed", it) }
        runCatching {
            SystemServiceHolder.windowManager.removeRotationWatcher(rotationWatcher)
        }.onFailure { Log.e(TAG, "removeRotationWatcher failed", it) }
        runCatching { FreeformWindowManager.removeWindow(getFreeformId()) }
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
