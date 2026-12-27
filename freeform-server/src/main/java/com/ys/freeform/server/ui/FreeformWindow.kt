package com.ys.freeform.server.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.IRotationWatcher
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.android.server.LocalServices
import com.android.server.ServiceThread
import com.android.server.wm.WindowManagerInternal
import com.ys.freeform.IYSFreeformDisplayCallback
import com.ys.freeform.server.util.Debug.dlog
import com.ys.freeform.server.util.Debug.slog
import com.ys.freeform.server.YSFreeformServiceHolder
import com.ys.freeform.server.SystemServiceHolder
import com.ys.freeform.server.ActivityRelaunchGuard
import com.ys.freeform.server.FreeformSettings
import com.ys.freeform.server.SidebarDialogGuard
import com.ys.freeform.server.util.dpToPx
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pixel insets of the default display's system bars for the current orientation. */
private data class SystemBarInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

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
    // Reused across touch events: forwarding runs at input rate and MotionEvent.obtain copies
    // the values, so allocating fresh arrays and pointer objects for every event was pure churn.
    private var touchPointerCoords = emptyArray<MotionEvent.PointerCoords>()
    private var touchPointerProperties = emptyArray<MotionEvent.PointerProperties>()
    private var contentBackground: Drawable? = null
    /** Scale applied to the floating controls so the bar still fits a shrunken window. */
    private var controlScale = 1f
    private var controlsScaledOnce = false
    /** Height of one control strip at the current [controlScale]; collapsed during a morph. */
    private var controlStripHeight = 0
    private var safeAreaUpdatePending = false
    /** Last visible IME height on the default display; 0 while the keyboard is hidden. */
    private var imeHeight = 0
    /** The full-window position before the keyboard lift; null when no lift is active. */
    private var imeBaseY: Int? = null
    /** True while the move handle is being dragged; the keyboard monitor must not move the window. */
    private var userMovingWindow = false
    private var userMoveStartY = 0
    /** Set after an IME-height read fails so the poll does not fill the log with the same error. */
    private var imeReadFailed = false
    /** Full-screen copy of the app that shrinks into this window after a task is moved here. */
    private var entryOverlay: EntryAnimationOverlay? = null
    /** Copy of this window that grows to fullscreen before the task returns to the main display. */
    private var exitOverlay: ExitAnimationOverlay? = null
    /** True once the task move has been issued, so early surface frames do not start the morph. */
    @Volatile
    private var entryAnimationArmed = false
    private var entryAnimationArmedAt = 0L
    private var entryAnimationScheduled = false
    /** Size and position of the first real frame; waits until a late relayout stops changing them. */
    private var entryAnimationFrameWidth = 0
    private var entryAnimationFrameHeight = 0
    private var entryAnimationFrameLeft = 0
    private var entryAnimationFrameTop = 0
    private val entryAnimationLocation = IntArray(2)
    /** Drives the minimize/iconify/restore copy; also the guard against re-entering a morph. */
    private var windowMorphAnimator: ValueAnimator? = null
    /** Snapshot copy shown while the real frame is hidden during a minimize/iconify transition. */
    private var morphOverlay: WindowMorphOverlay? = null
    /** Swaps the window for the copy once the copy has drawn; cancelled with the morph. */
    private var morphSwapTimeout: Runnable? = null
    /** Re-checks whether the hidden window has reached its target rect before the reveal. */
    private var morphRevealCheck: Runnable? = null
    private val morphTimeout = Runnable {
        Log.w(TAG, "window morph timed out")
        slog(TAG, "morph timeout t=${SystemClock.uptimeMillis()}")
        cancelWindowMorph(finish = true)
    }
    private val entryAnimationTimeout = Runnable {
        entryOverlay?.cancel()
        entryOverlay = null
        if (::freeformLayout.isInitialized) freeformLayout.alpha = 1f
    }
    /**
     * The overlay host does not receive IME insets (it is not focusable and ignores fit insets),
     * so watch the real IME height reported by WindowManagerService while the window is alive.
     */
    private val imeMonitorRunnable = object : Runnable {
        override fun run() {
            if (destroyed.get() || viewRemoved.get()) return
            runCatching { refreshImeAdjustment() }
                .onFailure { Log.w(TAG, "IME adjustment failed", it) }
            if (!destroyed.get() && !viewRemoved.get()) {
                handler.postDelayed(this, IME_POLL_INTERVAL_MS)
            }
        }
    }
    var displayId = Display.INVALID_DISPLAY
    var defaultDisplayWidth = context.resources.displayMetrics.widthPixels
    var defaultDisplayHeight = context.resources.displayMetrics.heightPixels
    private val hangUpGestureListener = HangUpGestureListener(this)
    private val destroyRunnable = Runnable { destroy("destroyRunnable", true) }
    private val releaseDisplayRunnable = Runnable {
        Log.i(TAG, "releaseDisplayRunnable: release ${getFreeformId()}, displayId=$displayId")
        SidebarDialogGuard.unregisterDisplay(displayId)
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
                    // A rotation invalidates both ends of a minimize/restore transition.
                    cancelWindowMorph(finish = true)
                    // Keyboard-lift coordinates are tied to the old screen orientation.
                    clearImeAdjustment(restorePosition = true)
                    defaultDisplayWidth = context.resources.displayMetrics.widthPixels
                    defaultDisplayHeight = context.resources.displayMetrics.heightPixels
                    // The freeform window rotates with the device. Resize the virtual display to
                    // the new shape so the app reflows into the new orientation instead of being
                    // stretched across a frame with the wrong aspect ratio.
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
                        scheduleSafeAreaUpdate()
                    }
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
        // The freeform window keeps the screen's width by default and a slightly shorter height.
        // Both percentages are user-tunable from the sidebar settings; see measureSize().
        // Total height of the floating control strips above and below the content at full scale
        // (2 x 32dp in dimens.xml). The strips shrink with the controls in landscape, so fitting
        // budgets them at the same scale as the content instead of always reserving 64dp.
        private const val CONTROL_STRIP_TOTAL_DP = 64
        // Breathing room between the whole floating window (including its control strips) and
        // the usable screen edges. The system bar insets are reserved on top of this.
        private const val SAFE_AREA_MARGIN_DP = 8
        // The controls shrink with the window when an app requests a shape that does not fit;
        // keep them usable on touch screens.
        private const val MIN_CONTROL_SCALE = 0.55f
        // If the moved app never produces a frame (for example it is stuck), do not leave the
        // fullscreen entry copy covering the screen forever. This is only a safety net: the morph
        // itself starts on the first real frame and runs for FreeformEntryAnimation.DURATION_MS.
        private const val ENTRY_ANIMATION_TIMEOUT_MS = 2500L
        // Minimum time between issuing the task move and shrinking the entry copy, so the first
        // (often empty) frame of the reflowed app is not what the animation shows.
        private const val ENTRY_MIN_FRAME_DELAY_MS = 64L
        // How long the window must keep the same size and position before the morph may start.
        private const val ENTRY_SETTLE_CHECK_MS = 64L
        // The window does not animate its own bounds; a snapshot copy drawn in an overlay window
        // makes the visible motion. It is then cross-faded out onto the window at its final state.
        private const val MORPH_ANIMATION_MS = 300L
        // Length of the cross-fade from the snapshot copy to the live window after the copy lands.
        private const val MORPH_REVEAL_MS = 220L
        // Part of the reveal spent showing the real window under the copy; the rest fades the copy.
        private const val REVEAL_WINDOW_SHARE = 0.45f
        // Never leave the snapshot copy covering the screen if its animator never finishes.
        private const val MORPH_TIMEOUT_MS = 1500L
        // How many frames the copy may wait at its target for the hidden window to finish laying
        // out there before revealing it anyway.
        private const val MORPH_REVEAL_WAIT_FRAMES = 10
        // If the copy's first frame never arrives (for example its window failed), swap anyway.
        private const val MORPH_FIRST_FRAME_TIMEOUT_MS = 100L
        // Hold the copy still for two frames while the window's hide and resize are applied, so
        // the copy never moves while the old window could still be visible around it.
        private const val MORPH_SWAP_DELAY_MS = 32L
        // How often to read the IME height while a floating window is open. Fast enough to track
        // the keyboard show/hide animation without animating the window ourselves.
        private const val IME_POLL_INTERVAL_MS = 50L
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
        // The first frame after a task move is the moment the floating window actually shows the
        // app, so it is also when the fullscreen entry copy may shrink onto it.
        if (!entryAnimationArmed) return
        val overlay = entryOverlay ?: return
        if (entryAnimationScheduled) return
        entryAnimationScheduled = true
        // Remember the size and screen position of the first real frame. The moved app often
        // re-requests its orientation (and therefore resizes/moves this window) a few frames
        // later; morphing onto the old bounds made the copy jump right as the buttons appeared.
        val root = freeformRootView
        entryAnimationFrameWidth = root.width
        entryAnimationFrameHeight = root.height
        root.getLocationOnScreen(entryAnimationLocation)
        entryAnimationFrameLeft = entryAnimationLocation[0]
        entryAnimationFrameTop = entryAnimationLocation[1]
        // The very first buffer can still be an empty frame while the moved task is being laid
        // out. Hold the fullscreen copy a moment longer so the morph starts from real content.
        val elapsed = SystemClock.uptimeMillis() - entryAnimationArmedAt
        val delay = (ENTRY_MIN_FRAME_DELAY_MS - elapsed).coerceAtLeast(0L)
        handler.postDelayed({ startEntryAnimationWhenSettled(overlay) }, delay)
    }

    /**
     * Starts the shrink once the floating window has stopped reflowing. A task move can trigger a
     * late relayout (usually an orientation request), and starting the morph first made the copy
     * land on the previous bounds, which looked like the app blinking just before the controls
     * appeared.
     */
    private fun startEntryAnimationWhenSettled(overlay: EntryAnimationOverlay) {
        if (entryOverlay !== overlay) return
        val root = freeformRootView
        if (root.width <= 0 || root.height <= 0) {
            // The window has not been laid out yet; try again on the next frame.
            entryAnimationScheduled = false
            return
        }
        root.getLocationOnScreen(entryAnimationLocation)
        val left = entryAnimationLocation[0]
        val top = entryAnimationLocation[1]
        if (root.width != entryAnimationFrameWidth || root.height != entryAnimationFrameHeight ||
            left != entryAnimationFrameLeft || top != entryAnimationFrameTop
        ) {
            entryAnimationFrameWidth = root.width
            entryAnimationFrameHeight = root.height
            entryAnimationFrameLeft = left
            entryAnimationFrameTop = top
            handler.postDelayed({ startEntryAnimationWhenSettled(overlay) }, ENTRY_SETTLE_CHECK_MS)
            return
        }
        if (overlay.start()) {
            // Keep tracking the running overlay until it removes itself; destroy/removeView must
            // still be able to cancel it during the animation. Refresh the safety timeout because
            // the morph starts after the initial frame wait.
            handler.removeCallbacks(entryAnimationTimeout)
            if (entryOverlay === overlay) {
                handler.postDelayed(entryAnimationTimeout, ENTRY_ANIMATION_TIMEOUT_MS)
                slog(
                    TAG,
                    "entry morph start t=${SystemClock.uptimeMillis()}" +
                        " rect=($left,$top ${root.width}x${root.height})" +
                        " screen=${defaultDisplayWidth}x$defaultDisplayHeight"
                )
            }
        } else {
            entryAnimationScheduled = false
        }
    }

    override fun onDisplayAdd(displayId: Int) {
        Log.i(TAG, "onDisplayAdd displayId=$displayId, $appConfig")
        handler.post {
            runCatching {
                this.displayId = displayId
                SidebarDialogGuard.registerDisplay(displayId)
                freeformTaskStackListener = FreeformTaskStackListener(displayId, this)
                SystemServiceHolder.activityTaskManager.registerTaskStackListener(freeformTaskStackListener)
                if (appConfig.taskId != -1) {
                    dlog(TAG, "moving taskId=${appConfig.taskId} to freeform display")
                    // Capture the app while it is still fullscreen and cover the display with that
                    // copy before moving the task. Otherwise the app is gone for the duration of
                    // the display transition and the empty frame flashes on screen.
                    val snapshot = FreeformEntryAnimation.captureTaskSnapshot(appConfig.taskId)
                    if (snapshot != null) {
                        entryOverlay = FreeformEntryAnimation.showOverlay(this, snapshot) { finished ->
                            if (entryOverlay === finished) entryOverlay = null
                            handler.removeCallbacks(entryAnimationTimeout)
                            slog(TAG, "entry morph end t=${SystemClock.uptimeMillis()}")
                        }
                        if (entryOverlay != null) {
                            handler.postDelayed(entryAnimationTimeout, ENTRY_ANIMATION_TIMEOUT_MS)
                        }
                    }
                    // The freeform display reports no touchscreen (it has no physical input
                    // device) and a different screen size, so moving the task changes
                    // CONFIG_TOUCHSCREEN and CONFIG_SCREEN_SIZE. Mark them handled on the live
                    // activities first, otherwise apps that do not list those fields in
                    // configChanges are recreated (the splash/reload at the end of the morph).
                    ActivityRelaunchGuard.markDisplayMoveHandled(appConfig.taskId)
                    freeformTaskStackListener!!.taskId = appConfig.taskId
                    runCatching {
                        // TODO: find a new way for this since getTaskDescription was removed in fwb commit a7cae90a991e
                        // if (SystemServiceHolder.activityTaskManager.getTaskDescription(appConfig.taskId) == null) {
                        //     throw Exception("stale task")
                        // }
                        SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(appConfig.taskId, displayId)
                    }
                    .onSuccess {
                        entryAnimationArmedAt = SystemClock.uptimeMillis()
                        entryAnimationArmed = true
                    }
                    .onFailure { e ->
                        Log.e(TAG, "failed to move task ${appConfig.taskId}: $e, fallback to startApp")
                        entryOverlay?.cancel()
                        entryOverlay = null
                        startApp()
                    }
                    if (entryOverlay == null) freeformLayout.alpha = 1f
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
            // Map the touch from the laid-out TextureView into the virtual display. The view is
            // the source of truth: after a device rotation the host window is smaller than the
            // virtual display, and a cached scale can be stale, which made part of the window
            // forward touches outside the app.
            val scaleX = if (view.width > 0 && freeformConfig.freeformWidth > 0) {
                freeformConfig.freeformWidth.toFloat() / view.width
            } else {
                freeformConfig.scale
            }
            val scaleY = if (view.height > 0 && freeformConfig.freeformHeight > 0) {
                freeformConfig.freeformHeight.toFloat() / view.height
            } else {
                freeformConfig.scale
            }
            val pointerCount = event.pointerCount
            if (touchPointerCoords.size < pointerCount) {
                val capacity = max(pointerCount, 4)
                touchPointerCoords = Array(capacity) { MotionEvent.PointerCoords() }
                touchPointerProperties = Array(capacity) { MotionEvent.PointerProperties() }
            }
            for (i in 0 until pointerCount) {
                val coords = touchPointerCoords[i]
                event.getPointerCoords(i, coords)
                coords.x *= scaleX
                coords.y *= scaleY
                event.getPointerProperties(i, touchPointerProperties[i])
            }

            val newEvent = MotionEvent.obtain(
                event.downTime,
                event.eventTime,
                event.action,
                pointerCount,
                touchPointerProperties,
                touchPointerCoords,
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
            // Follow the current screen orientation so the freeform window rotates with the app.
            // The virtual display is resized to match, so the app reflows into the new shape.
            // Width and height percentages come from the sidebar settings so the window size is
            // user-tunable; the defaults keep the approved 60% x 53% window.
            width = (defaultDisplayWidth * configuredWindowWidthPercent() / 100f).roundToInt()
            height = (defaultDisplayHeight * configuredWindowHeightPercent() / 100f).roundToInt()
        }
        fitFreeformWindowToScreen()
        dlog(TAG, "measureSize: width=${freeformConfig.width} height=${freeformConfig.height}")
        updateHangUpSize()
    }

    private fun configuredWindowWidthPercent(): Int = FreeformSettings.windowWidthPercent(context)

    private fun configuredWindowHeightPercent(): Int = FreeformSettings.windowHeightPercent(context)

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
        val widthPercent = configuredWindowWidthPercent() / 100f
        val heightPercent = configuredWindowHeightPercent() / 100f
        if (portrait) {
            freeformConfig.width = (shortSide * widthPercent).roundToInt()
            freeformConfig.height = (longSide * heightPercent).roundToInt()
        } else {
            freeformConfig.width = (longSide * widthPercent).roundToInt()
            freeformConfig.height = (shortSide * heightPercent).roundToInt()
        }
        dlog(TAG, "applyNaturalSize: portrait=$portrait ${freeformConfig.width}x${freeformConfig.height}")
    }

    /**
     * Keep the window reachable when an app requests the other orientation while the fixed-size
     * window would not fit on the current screen. The floating control strips are not part of
     * [freeformConfig], so they are budgeted at the same scale as the content (they shrink with
     * the window). Only the real system bar insets of the current orientation are reserved;
     * reserving the portrait navigation bar height in landscape made the window needlessly small.
     */
    fun fitFreeformWindowToScreen() {
        if (freeformConfig.width <= 0 || freeformConfig.height <= 0) return
        val margin = SAFE_AREA_MARGIN_DP.dpToPx(context).toFloat()
        val insets = safeAreaInsets()
        val usableWidth = (defaultDisplayWidth - insets.left - insets.right).coerceAtLeast(1)
        val usableHeight = (defaultDisplayHeight - insets.top - insets.bottom).coerceAtLeast(1)
        val maxWidth = (usableWidth - 2 * margin).coerceAtLeast(1f)
        val maxHeight = (usableHeight - 2 * margin).coerceAtLeast(1f)
        val strips = CONTROL_STRIP_TOTAL_DP.dpToPx(context).toFloat()

        // The strip height follows the control scale, so it shrinks with the content. Solve for
        // the content scale that makes content + scaled strips fit; below the minimum control
        // scale the strips stop shrinking, so reserve that floor instead.
        val widthFit = maxWidth / freeformConfig.width
        val heightFit = maxHeight / (freeformConfig.height + strips)
        val fit = if (heightFit >= MIN_CONTROL_SCALE) {
            minOf(1f, widthFit, heightFit)
        } else {
            minOf(
                1f,
                widthFit,
                (maxHeight - strips * MIN_CONTROL_SCALE) / freeformConfig.height
            )
        }
        if (fit >= 1f) return
        freeformConfig.width = max(1, (freeformConfig.width * fit).roundToInt())
        freeformConfig.height = max(1, (freeformConfig.height * fit).roundToInt())
        dlog(
            TAG,
            "fitFreeformWindowToScreen: ${freeformConfig.width}x${freeformConfig.height}" +
                " usable=${usableWidth}x$usableHeight fit=$fit"
        )
    }

    /**
     * Move the host window only as far as needed so the complete window, including the top and
     * bottom control strips, stays inside the usable screen area. The window is addressed by its
     * center, so the comparison is done against the measured layout size rather than the window
     * params.
     */
    fun ensureFreeformInSafeArea() {
        // The target state already clamps the window while it is hidden; a delayed layout pass
        // moving it mid-transition would leave the live window away from the copy's landing rect.
        if (isMorphActive()) return
        if (freeformConfig.width <= 0 || freeformConfig.height <= 0) return
        if (!::freeformLayout.isInitialized) return
        val layoutWidth = freeformLayout.width.takeIf { it > 0 } ?: freeformConfig.width
        val layoutHeight = currentLayoutHeight()
        if (!userMovingWindow && imeHeight > 0 && imeBaseY != null) {
            // Clamp the user's real position, then re-apply the keyboard lift. Clamping the
            // already-lifted window would otherwise pull its off-screen top back down (or leave
            // it overlapping the keyboard after a layout change).
            windowParams.y = imeBaseY ?: windowParams.y
            clampToSafeArea(layoutWidth, layoutHeight)
            imeBaseY = windowParams.y
            val ime = readImeHeight()
            if (ime > 0) {
                imeHeight = ime
                windowParams.y = imeTargetY(windowParams.y, layoutHeight, ime)
            } else {
                imeHeight = 0
                imeBaseY = null
            }
        } else {
            clampToSafeArea(layoutWidth, layoutHeight)
        }
        dlog(
            TAG,
            "ensureFreeformInSafeArea: (${windowParams.x},${windowParams.y})" +
                " layout=${layoutWidth}x$layoutHeight" +
                " insets=${safeAreaInsets()} ime=$imeHeight"
        )
        runCatching {
            windowManager.updateViewLayout(freeformLayout, windowParams)
        }.onFailure { Log.e(TAG, "ensureFreeformInSafeArea update failed", it) }
    }

    private fun currentLayoutHeight(): Int =
        freeformLayout.height.takeIf { it > 0 }
            ?: (freeformConfig.height + CONTROL_STRIP_TOTAL_DP.dpToPx(context).roundToInt())

    private fun startImeMonitor() {
        handler.removeCallbacks(imeMonitorRunnable)
        handler.postDelayed(imeMonitorRunnable, IME_POLL_INTERVAL_MS)
    }

    private fun stopImeMonitor() {
        handler.removeCallbacks(imeMonitorRunnable)
    }

    private fun readImeHeight(): Int {
        val manager: WindowManagerInternal? = windowManagerInt
        if (manager == null) return 0
        val height = runCatching {
            manager.getInputMethodWindowVisibleHeight(Display.DEFAULT_DISPLAY)
        }.onFailure { error ->
            if (!imeReadFailed) {
                imeReadFailed = true
                Log.w(TAG, "IME height unavailable", error)
            }
        }.getOrNull()
        if (height == null) return 0
        imeReadFailed = false
        return height.coerceAtLeast(0)
    }

    /**
     * Move the window up just enough to keep its bottom edge above the keyboard. The top is
     * allowed to leave the safe area (or the screen) when the keyboard is too tall to fit both.
     * The calculation always starts from [baseY], so a changing keyboard height never compounds.
     */
    private fun imeTargetY(baseY: Int, layoutHeight: Int, ime: Int): Int {
        if (ime <= 0) return baseY
        val margin = SAFE_AREA_MARGIN_DP.dpToPx(context).roundToInt()
        // getInputMethodWindowVisibleHeight() is measured above the system-bar/dock bottom, so
        // convert it back to a bottom inset from the physical screen edge.
        val imeTop = defaultDisplayHeight - (safeAreaInsets().bottom + ime)
        val highestAllowedTop = imeTop - margin - layoutHeight
        val baseTop = (defaultDisplayHeight - layoutHeight) / 2 + baseY
        if (baseTop <= highestAllowedTop) return baseY
        return highestAllowedTop - (defaultDisplayHeight - layoutHeight) / 2
    }

    private fun refreshImeAdjustment() {
        if (!::freeformLayout.isInitialized) return
        if (userMovingWindow || safeAreaUpdatePending || isMorphActive() ||
            entryOverlay != null || exitOverlay != null ||
            freeformConfig.isHangUp || freeformConfig.isIconified
        ) {
            return
        }
        val ime = readImeHeight()
        val baseY = imeBaseY
        if (ime <= 0) {
            imeHeight = 0
            if (baseY == null) return
            imeBaseY = null
            if (windowParams.y != baseY) {
                windowParams.y = baseY
                Log.i(TAG, "IME hidden: restore y=$baseY")
                updateWindowLayout("IME hide")
            }
            return
        }
        imeHeight = ime
        val anchorY = baseY ?: windowParams.y.also { imeBaseY = it }
        val targetY = imeTargetY(anchorY, currentLayoutHeight(), ime)
        if (windowParams.y != targetY) {
            windowParams.y = targetY
            dlog(TAG, "IME visible height=$ime: y=$anchorY -> $targetY")
            updateWindowLayout("IME show")
        }
    }

    /** Drops the keyboard offset; optionally restores the unshifted position before a relayout. */
    private fun clearImeAdjustment(restorePosition: Boolean) {
        val baseY = imeBaseY
        imeHeight = 0
        imeBaseY = null
        if (restorePosition && baseY != null) windowParams.y = baseY
    }

    private fun updateWindowLayout(reason: String) {
        runCatching {
            windowManager.updateViewLayout(freeformLayout, windowParams)
        }.onFailure { Log.e(TAG, "$reason update failed", it) }
    }

    /**
     * Called by the move handle when a drag starts so keyboard tracking does not fight the finger.
     */
    fun onUserMoveStarted() {
        userMovingWindow = true
        userMoveStartY = windowParams.y
    }

    /**
     * Called when the move drag ends. A real drag while the keyboard is open becomes the new
     * restore position, but a tap without movement keeps the original pre-keyboard position.
     */
    fun onUserMoveFinished() {
        userMovingWindow = false
        if (!::freeformLayout.isInitialized) return
        val moved = windowParams.y != userMoveStartY
        if (imeHeight <= 0) return
        val ime = readImeHeight()
        val baseY = imeBaseY
        if (ime <= 0) {
            imeHeight = 0
            imeBaseY = null
            if (!moved && baseY != null && windowParams.y != baseY) {
                windowParams.y = baseY
                updateWindowLayout("IME hide after move")
            }
            return
        }
        imeHeight = ime
        if (moved) imeBaseY = windowParams.y
        val anchorY = imeBaseY ?: windowParams.y.also { imeBaseY = it }
        val targetY = imeTargetY(anchorY, currentLayoutHeight(), ime)
        if (windowParams.y != targetY) {
            windowParams.y = targetY
            updateWindowLayout("IME after move")
        }
    }

    /**
     * Clamps [windowParams] so a [layoutWidth] x [layoutHeight] window (strips included) stays
     * inside the usable screen area. Only changes the params; the caller relayouts the window.
     */
    private fun clampToSafeArea(layoutWidth: Int, layoutHeight: Int) {
        val margin = SAFE_AREA_MARGIN_DP.dpToPx(context).roundToInt()
        val insets = safeAreaInsets()

        val left = (defaultDisplayWidth - layoutWidth) / 2 + windowParams.x
        val minLeft = insets.left + margin
        val maxLeft = max(minLeft, defaultDisplayWidth - insets.right - layoutWidth - margin)
        windowParams.x += left.coerceIn(minLeft, maxLeft) - left

        val top = (defaultDisplayHeight - layoutHeight) / 2 + windowParams.y
        val minTop = insets.top + margin
        val maxTop = max(minTop, defaultDisplayHeight - insets.bottom - layoutHeight - margin)
        windowParams.y += top.coerceIn(minTop, maxTop) - top
    }

    /**
     * Runs [ensureFreeformInSafeArea] once the pending layout pass has measured the resized
     * content and the scaled control strips. Calling it immediately after changing the window
     * would still see the old measured height and could leave the bottom strip off screen.
     */
    fun scheduleSafeAreaUpdate() {
        if (!::freeformLayout.isInitialized || safeAreaUpdatePending) return
        safeAreaUpdatePending = true
        val layout = freeformLayout
        layout.viewTreeObserver.addOnGlobalLayoutListener(
            object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (layout.viewTreeObserver.isAlive) {
                        layout.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    }
                    safeAreaUpdatePending = false
                    ensureFreeformInSafeArea()
                }
            }
        )
    }

    /**
     * Scale the floating controls with the window when an app-requested shape had to be clamped
     * to the current screen; keeping the full-sized buttons would make the bar wider than the
     * window and push the side buttons outside the visible surface.
     */
    private fun applyControlScale() {
        if (!::freeformLayout.isInitialized ||
            !::topControlsView.isInitialized ||
            !::bottomControlsView.isInitialized
        ) {
            return
        }
        val naturalWidth = min(defaultDisplayWidth, defaultDisplayHeight) *
                configuredWindowWidthPercent() / 100f
        if (naturalWidth <= 0f) return
        val windowWidth = freeformConfig.width
        val scale = (windowWidth / naturalWidth).coerceIn(MIN_CONTROL_SCALE, 1f)
        if (controlsScaledOnce && abs(scale - controlScale) < 0.005f) return
        controlScale = scale
        controlsScaledOnce = true
        dlog(TAG, "applyControlScale: $scale (window width=$windowWidth)")

        fun dimen(name: String, fallbackDp: Float): Int {
            val value = resourceHolder.getDimension(name)
            return if (value > 0) value else fallbackDp.dpToPx(context).roundToInt()
        }

        fun scaled(value: Int): Int = max(1, (value * scale).roundToInt())

        val target = scaled(dimen("window_control_target_size", 30f))
        val padding = scaled(dimen("window_control_icon_padding", 6.5f))
        val spacing = scaled(dimen("window_control_spacing", 10f))
        val edge = scaled(dimen("window_control_edge_inset", 8f))
        val stripHeight = scaled(dimen("window_control_strip_height", 32f))
        // Remember the height both strips use so a morph can close them together with the
        // content. Hiding them with GONE only at the end would resize the window surface in the
        // last frame, which snapped the content on device.
        controlStripHeight = stripHeight
        val handleWidth = scaled(dimen("window_move_handle_width", 72f))
        val handleHeight = scaled(dimen("window_move_handle_height", 4f))

        fun size(view: View?) {
            view ?: return
            view.layoutParams = view.layoutParams.apply {
                width = target
                height = target
            }
            if (view is ImageView) view.setPadding(padding, padding, padding, padding)
        }

        fun margins(view: View?, start: Int, end: Int) {
            view ?: return
            val params = view.layoutParams
            if (params is ViewGroup.MarginLayoutParams) {
                params.marginStart = start
                params.marginEnd = end
                view.layoutParams = params
            }
        }

        size(freeformLayout.findViewWithTag<View>("maximizeView"))
        size(freeformLayout.findViewWithTag<View>("minimizeView"))
        size(freeformLayout.findViewWithTag<View>("closeView"))
        size(freeformLayout.findViewWithTag<View>("iconifyView"))
        size(freeformLayout.findViewWithTag<View>("backView"))
        margins(freeformLayout.findViewWithTag<View>("minimizeView"), spacing, 0)
        margins(freeformLayout.findViewWithTag<View>("closeView"), spacing, 0)
        margins(topControlsView, 0, edge)

        val moveHandle = freeformLayout.findViewWithTag<ViewGroup>("moveHandleView")
        moveHandle?.layoutParams?.let { it.width = handleWidth }
        (moveHandle?.getChildAt(0))?.layoutParams?.let { it.height = handleHeight }

        topControlsView.layoutParams = topControlsView.layoutParams.apply {
            height = stripHeight
        }
        bottomControlsView.layoutParams = bottomControlsView.layoutParams.apply {
            height = stripHeight
        }
        freeformLayout.requestLayout()
    }

    /**
     * Insets of the system bars on the default display for the current orientation. The dimen
     * resources only describe the portrait bars, so a landscape window was reserving the tall
     * portrait navigation bar even though the bar is on the side (or not present).
     */
    private fun systemBarInsets(): SystemBarInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val insets = windowManager.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
                return SystemBarInsets(insets.left, insets.top, insets.right, insets.bottom)
            }.onFailure { Log.w(TAG, "currentWindowMetrics unavailable", it) }
        }
        return SystemBarInsets(0, statusBarHeight(), 0, navigationBarHeight())
    }

    /**
     * Area the floating window must stay inside: the system bars plus the display cutout. The
     * window itself is allowed to lay out behind the cutout (ALWAYS), so its own safe-area
     * clamping is what keeps the visible frame clear of the notch.
     */
    private fun safeAreaInsets(): SystemBarInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val windowInsets = windowManager.currentWindowMetrics.windowInsets
                val bars = windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
                val cutout = windowInsets.displayCutout
                return SystemBarInsets(
                    max(bars.left, cutout?.safeInsetLeft ?: 0),
                    max(bars.top, cutout?.safeInsetTop ?: 0),
                    max(bars.right, cutout?.safeInsetRight ?: 0),
                    max(bars.bottom, cutout?.safeInsetBottom ?: 0)
                )
            }.onFailure { Log.w(TAG, "currentWindowMetrics unavailable", it) }
        }
        return SystemBarInsets(0, statusBarHeight(), 0, navigationBarHeight())
    }

    /** Height of the status bar, so the window is not tucked underneath it. */
    @SuppressLint("DiscouragedApi")
    private fun statusBarHeight(): Int = runCatching {
        val resources = context.resources
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) resources.getDimensionPixelSize(id) else 0
    }.getOrDefault(0)

    /** Height of the navigation bar, so the bottom controls stay tap-able. */
    @SuppressLint("DiscouragedApi")
    private fun navigationBarHeight(): Int = runCatching {
        val resources = context.resources
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        if (id > 0) resources.getDimensionPixelSize(id) else 0
    }.getOrDefault(0)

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
        // Scale the controls before the first layout in case the window had to be clamped to fit
        // a smaller screen than the shape the app asked for.
        applyControlScale()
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
            WindowFrameCompat.useFullDisplayFrame(this)
        }
        WindowFrameCompat.disableMoveAnimation(windowParams)
        // Hide the frame until the fullscreen entry copy is in place: a task move takes a moment
        // and an empty rounded frame would otherwise flash before the app appears.
        if (appConfig.taskId != -1) freeformLayout.alpha = 0f
        runCatching {
            windowManager.addView(freeformLayout, windowParams)
            SystemServiceHolder.windowManager.watchRotation(rotationWatcher, Display.DEFAULT_DISPLAY)
            registerSecureContentListener()
            scheduleSafeAreaUpdate()
            startImeMonitor()
        }.onFailure {
            Log.e(TAG, "addView failed: $it")
            return false
        }
        return true
    }

    /**
     * Position memory for the full window in the orientation currently on screen. Device rotation
     * changes the usable screen, so a coordinate saved in one orientation must not be reused in
     * the other; keeping one slot per orientation lets the window be restored where it belongs.
     */
    private fun currentWindowPosition(): SavedPosition =
        if (defaultDisplayWidth > defaultDisplayHeight) freeformConfig.landscapeWindowPosition
        else freeformConfig.portraitWindowPosition

    /** Remembered full-window position to restore to when the floating app icon is tapped. */
    private fun currentIconRestorePosition(): SavedPosition =
        if (defaultDisplayWidth > defaultDisplayHeight) freeformConfig.landscapeIconPosition
        else freeformConfig.portraitIconPosition

    /**
     * Animate the window shrinking to the live miniature or its icon, or growing back.
     *
     * The visible motion is drawn by [WindowMorphOverlay], a snapshot copy in its own full-screen
     * window, while the real window is hidden and switched to its target bounds in one step.
     * Animating the real window's bounds moved and resized its surface every frame, so the system
     * scaled the previous frame's buffer into the new bounds; that read on device as the window
     * shaking while it shrank. The copy uses view transforms only, and the live window is faded
     * back in underneath it when the copy lands.
     *
     * [applyTargetState] runs while the frame is hidden, so it may resize, move and reconfigure
     * the window freely; it is also the state the user interacts with after the morph.
     */
    private fun animateWindowMorph(
        iconMode: MorphIconMode,
        duration: Long,
        applyTargetState: () -> Unit,
    ) {
        cancelWindowMorph(finish = false)
        if (!::freeformView.isInitialized || freeformView.width <= 0 || freeformView.height <= 0) {
            applyTargetState()
            revealFrame()
            return
        }
        val location = IntArray(2)
        freeformView.getLocationOnScreen(location)
        val start = Rect(
            location[0], location[1],
            location[0] + freeformView.width, location[1] + freeformView.height
        )
        // Capture at the virtual display's resolution: that is the frame the app really rendered.
        // Restoring from the miniature or the icon grows this copy back to the full window, and a
        // copy taken at the miniature's own size would only be a soft upscale of it.
        val captureWidth = freeformConfig.freeformWidth.takeIf { it > 0 } ?: freeformView.width
        val captureHeight = freeformConfig.freeformHeight.takeIf { it > 0 } ?: freeformView.height
        slog(
            TAG,
            "morph $iconMode start t=${SystemClock.uptimeMillis()} view=$start" +
                " capture=${captureWidth}x$captureHeight" +
                " window=(${windowParams.x},${windowParams.y})" +
                " display=${defaultDisplayWidth}x$defaultDisplayHeight" +
                " bars=${systemBarInsets()} safe=${safeAreaInsets()}"
        )
        val bitmap = runCatching {
            freeformView.getBitmap(captureWidth, captureHeight)
        }.getOrNull()
        if (bitmap == null) {
            // Without a copy the transition cannot be animated; just switch states.
            slog(TAG, "morph $iconMode skipped: no snapshot")
            applyTargetState()
            revealFrame()
            return
        }

        // Put the copy on screen *before* hiding the window. The copy covers exactly the pixels
        // the window shows, so adding it is invisible; from here on the screen stays covered while
        // the window is hidden, resized and moved in one step.
        val overlay = FreeformWindowMorph.showOverlay(
            this, bitmap, start, iconMode,
            if (iconMode == MorphIconMode.NONE) null else iconView.drawable,
            if (iconMode == MorphIconMode.NONE) 0 else iconView.paddingLeft,
        )
        if (overlay == null) {
            slog(TAG, "morph $iconMode skipped: no overlay")
            applyTargetState()
            revealFrame()
            return
        }
        morphOverlay = overlay

        // Wait until the copy has drawn its first frame before hiding the window. The overlay has
        // no buffer before that, so hiding first left the window's area blank for a frame at the
        // start of every transition. The copy shows the same pixels, so the wait is invisible; the
        // timeout keeps the transition going if the first frame never arrives.
        val swap = Runnable {
            morphSwapTimeout?.let { freeformLayout.removeCallbacks(it) }
            morphSwapTimeout = null
            // This runs from the view's message queue, not inside a click listener: a failure
            // must not take system_server down.
            runCatching { beginWindowSwap(overlay, iconMode, duration, applyTargetState) }
                .onFailure {
                    Log.e(TAG, "window morph swap failed", it)
                    cancelWindowMorph(finish = true)
                }
        }
        morphSwapTimeout = swap
        freeformLayout.postDelayed(swap, MORPH_FIRST_FRAME_TIMEOUT_MS)
        overlay.whenFirstFrameDrawn { swap.run() }
    }

    /**
     * Hides the real frame and switches it to its target state while the copy covers the screen,
     * then starts the copy moving. Runs only after the copy has produced a frame.
     */
    private fun beginWindowSwap(
        overlay: WindowMorphOverlay,
        iconMode: MorphIconMode,
        duration: Long,
        applyTargetState: () -> Unit,
    ) {
        if (morphOverlay !== overlay || windowMorphAnimator != null) return
        if (!::freeformLayout.isInitialized) {
            morphOverlay = null
            overlay.remove()
            return
        }
        freeformLayout.postDelayed(morphTimeout, MORPH_TIMEOUT_MS)

        // Hide through the window alpha, not the view alpha: the window manager applies the alpha
        // together with the new bounds in one surface transaction, so the buffer from before the
        // resize is never shown scaled into the new frame.
        windowParams.alpha = 0f
        freeformLayout.alpha = 0f
        applyTargetState()

        // The window's containing frame is the full display and the app content is centred
        // between the two equal control strips, so the content rect starts at the same rounded
        // top-left Gravity.apply computes for the window. Using the same integer division avoids
        // a one-pixel offset when the content size and the display have different parity.
        val contentWidth = freeformRootView.layoutParams.width
        val contentHeight = freeformRootView.layoutParams.height
        val contentLeft = (defaultDisplayWidth - contentWidth) / 2 + windowParams.x
        val contentTop = (defaultDisplayHeight - contentHeight) / 2 + windowParams.y
        val end = Rect(
            contentLeft, contentTop,
            contentLeft + contentWidth, contentTop + contentHeight
        )
        overlay.setEndRect(end)
        overlay.setProgress(0f)
        dlog(TAG, "morph $iconMode from ${overlay.startRect} to $end")
        slog(
            TAG,
            "morph $iconMode swap t=${SystemClock.uptimeMillis()}" +
                " from=${overlay.startRect} to=$end content=${contentWidth}x$contentHeight" +
                " params=(${windowParams.x},${windowParams.y})" +
                " strips=${topControlsView.layoutParams.height}/" +
                "${bottomControlsView.layoutParams.height}"
        )

        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            // Hold the copy still until the window's hide and resize have certainly been applied.
            // Moving in the same frame could leave the old window visible around the smaller copy.
            startDelay = MORPH_SWAP_DELAY_MS
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { valueAnimator ->
                overlay.setProgress(valueAnimator.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (windowMorphAnimator !== animation) return
                    windowMorphAnimator = null
                    waitForLiveTarget(overlay, 0)
                }
            })
        }
        // Publish before starting: with the system animation scale at zero the animator can
        // finish inside start(), and the end callback must recognise it.
        windowMorphAnimator = animation
        animation.start()
    }

    /** Current rect of the live app content in screen coordinates. */
    private fun liveContentRect(): Rect {
        val location = IntArray(2)
        freeformView.getLocationOnScreen(location)
        return Rect(
            location[0], location[1],
            location[0] + freeformView.width, location[1] + freeformView.height
        )
    }

    /**
     * Waits for the hidden window to finish laying out at the copy's target rect before showing
     * it. A relayout is asynchronous, so if the morph ends quickly (for example with the system
     * animation scale at zero) the window could still be at its old bounds when revealed and then
     * snap to the new ones. Waiting happens while the window is hidden, so it is invisible.
     */
    private fun waitForLiveTarget(overlay: WindowMorphOverlay, attempt: Int) {
        if (morphOverlay !== overlay) return
        if (!::freeformLayout.isInitialized) {
            morphOverlay = null
            overlay.remove()
            revealFrame()
            return
        }
        val live = liveContentRect()
        val target = overlay.targetRect
        val matches = abs(live.left - target.left) <= 1 &&
                abs(live.top - target.top) <= 1 &&
                abs(live.width() - target.width()) <= 1 &&
                abs(live.height() - target.height()) <= 1
        if (matches || attempt >= MORPH_REVEAL_WAIT_FRAMES) {
            if (!matches) {
                slog(
                    TAG,
                    "morph reveal live rect $live != target $target after $attempt frames"
                )
            }
            startMorphReveal(overlay)
            return
        }
        val check = Runnable { waitForLiveTarget(overlay, attempt + 1) }
        morphRevealCheck = check
        freeformLayout.postOnAnimation(check)
    }

    /**
     * Show the live window under the copy and cross-fade the two. Both show the same app content
     * at the same bounds, so the content does not visibly change; the control strips fade in with
     * the window.
     */
    private fun startMorphReveal(overlay: WindowMorphOverlay) {
        morphRevealCheck = null
        if (morphOverlay !== overlay) return
        freeformLayout.removeCallbacks(morphTimeout)
        // Cover the reveal with the same safety net in case its animator never finishes.
        freeformLayout.postDelayed(morphTimeout, MORPH_TIMEOUT_MS)
        val live = liveContentRect()
        slog(
            TAG,
            "morph reveal start t=${SystemClock.uptimeMillis()}" +
                " target=${overlay.targetRect} live=$live" +
                " params=(${windowParams.x},${windowParams.y})"
        )
        windowParams.alpha = 1f
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "show frame after morph failed", it) }
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MORPH_REVEAL_MS
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                if (fraction <= REVEAL_WINDOW_SHARE) {
                    // The copy still covers the content, so only the strips appear: show the real
                    // window fully before the copy starts to go away. Cross-fading two partially
                    // transparent copies of the same content let the background bleed through and
                    // made the window dim for a moment.
                    freeformLayout.alpha = fraction / REVEAL_WINDOW_SHARE
                } else {
                    freeformLayout.alpha = 1f
                    overlay.alpha = 1f -
                            (fraction - REVEAL_WINDOW_SHARE) / (1f - REVEAL_WINDOW_SHARE)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (windowMorphAnimator !== animation) return
                    windowMorphAnimator = null
                    freeformLayout.removeCallbacks(morphTimeout)
                    freeformLayout.alpha = 1f
                    if (morphOverlay === overlay) morphOverlay = null
                    overlay.remove()
                    slog(TAG, "morph reveal end t=${SystemClock.uptimeMillis()}")
                }
            })
        }
        windowMorphAnimator = animation
        animation.start()
    }

    /** Show the frame immediately: the morph was cancelled, or there was no copy to animate. */
    private fun revealFrame() {
        if (!::freeformLayout.isInitialized) return
        freeformLayout.alpha = 1f
        windowParams.alpha = 1f
        runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
            .onFailure { Log.e(TAG, "show frame failed", it) }
    }

    /** Stop the current transition. [finish] shows the frame instead of leaving it hidden. */
    internal fun cancelWindowMorph(finish: Boolean) {
        val overlay = morphOverlay
        val animator = windowMorphAnimator
        val swap = morphSwapTimeout
        val revealCheck = morphRevealCheck
        if (overlay == null && animator == null && swap == null && revealCheck == null) return
        slog(
            TAG,
            "morph cancel t=${SystemClock.uptimeMillis()} finish=$finish" +
                " overlay=${overlay != null} animator=${animator != null}" +
                " swap=${swap != null} revealCheck=${revealCheck != null}"
        )
        if (::freeformLayout.isInitialized) {
            freeformLayout.removeCallbacks(morphTimeout)
            swap?.let { freeformLayout.removeCallbacks(it) }
            revealCheck?.let { freeformLayout.removeCallbacks(it) }
        }
        morphSwapTimeout = null
        morphRevealCheck = null
        morphOverlay = null
        windowMorphAnimator = null
        animator?.cancel()
        overlay?.remove()
        if (finish) revealFrame()
    }

    /** True from the moment the copy is added until its reveal has finished. */
    private fun isMorphActive(): Boolean =
        windowMorphAnimator != null || morphOverlay != null

    /**
     * Minimize the window to a live, scaled-down copy of itself, or restore it.
     * Called in system handler.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun handleHangUp() {
        Log.i(TAG, "handleHangUp isHangUp=${freeformConfig.isHangUp}")
        if (isMorphActive()) return
        if (freeformConfig.isHangUp) animateRestoreFromHangUp() else animateToHangUp()
    }

    private fun animateToHangUp() {
        val startX = windowParams.x
        // Save the user's real position, not the temporary keyboard lift.
        val startY = imeBaseY ?: windowParams.y
        currentWindowPosition().apply {
            x = startX
            y = startY
        }
        clearImeAdjustment(restorePosition = false)

        updateHangUpSize()
        val endWidth = freeformConfig.hangUpWidth
        val endHeight = freeformConfig.hangUpHeight
        val margin = MINIMIZED_EDGE_MARGIN_DP.dpToPx(context).roundToInt()
        val verticalMargin = MINIMIZED_VERTICAL_MARGIN_DP.dpToPx(context).roundToInt()
        // Window gravity is CENTER, so (0, 0) is the middle of the screen: a positive x moves
        // right and a negative y moves up.
        val defaultX = defaultDisplayWidth / 2 - endWidth / 2 - margin
        val defaultY = -(defaultDisplayHeight / 2 - endHeight / 2) +
                statusBarHeight() + verticalMargin
        val maxX = max(0, defaultDisplayWidth / 2 - endWidth / 2 - margin)
        val maxY = max(defaultY, defaultDisplayHeight / 2 - endHeight / 2 - verticalMargin)
        val minY = defaultY
        val endX = (if (freeformConfig.inHangUpX != NO_HANG_UP_POSITION)
            freeformConfig.inHangUpX else defaultX).coerceIn(-maxX, maxX)
        val endY = (if (freeformConfig.inHangUpY != NO_HANG_UP_POSITION)
            freeformConfig.inHangUpY else defaultY).coerceIn(minY, maxY)

        animateWindowMorph(MorphIconMode.NONE, MORPH_ANIMATION_MS) {
            freeformConfig.isHangUp = true
            minimizedCloseView.visibility = View.GONE
            topControlsView.visibility = View.GONE
            topControlsView.alpha = 1f
            topControlsView.layoutParams = topControlsView.layoutParams.apply {
                height = 0
            }
            bottomControlsView.visibility = View.GONE
            bottomControlsView.alpha = 1f
            bottomControlsView.layoutParams = bottomControlsView.layoutParams.apply {
                height = 0
            }
            freeformConfig.inHangUpX = endX
            freeformConfig.inHangUpY = endY
            toHangUp()
            installHangUpTouchListener()
        }
    }

    private fun animateRestoreFromHangUp() {
        // Remember where the miniature was left so it can be dropped back there next time.
        freeformConfig.inHangUpX = windowParams.x
        freeformConfig.inHangUpY = windowParams.y
        val endWidth = freeformConfig.width
        val endHeight = freeformConfig.height
        val savedPosition = currentWindowPosition()
        // The window was minimized before a rotation, so no coordinate exists for this
        // orientation. Center it rather than restoring an off-screen position.
        val endX = if (savedPosition.isSet) savedPosition.x else 0
        val endY = if (savedPosition.isSet) savedPosition.y else 0

        animateWindowMorph(MorphIconMode.NONE, MORPH_ANIMATION_MS) {
            // Apply every visible and logical change only once the copy covers the window. The
            // miniature must look untouched between the tap and that swap.
            applyControlScale()
            freeformConfig.isHangUp = false
            windowParams.flags =
                windowParams.flags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            minimizedCloseView.visibility = View.GONE
            topControlsView.visibility = View.VISIBLE
            bottomControlsView.visibility = View.VISIBLE
            topControlsView.alpha = 1f
            bottomControlsView.alpha = 1f
            // The morph may be cancelled mid-way (rotation); the strips must end at their full
            // height whenever they are visible again.
            topControlsView.layoutParams = topControlsView.layoutParams.apply {
                height = controlStripHeight
            }
            bottomControlsView.layoutParams = bottomControlsView.layoutParams.apply {
                height = controlStripHeight
            }
            freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
                width = endWidth
                height = endHeight
            }
            freeformRootView.requestLayout()
            windowParams.x = endX
            windowParams.y = endY
            freeformView.setOnTouchListener(this@FreeformWindow)
            // A rotation may have happened while minimized, so make sure the restored window is
            // still reachable on the current screen. Clamp now, while the frame is hidden: a
            // safe-area pass that ran after the next layout used to move the window mid-morph, so
            // the copy landed where the window had only briefly been and the reveal jumped.
            clampToSafeArea(endWidth, endHeight + controlStripHeight * 2)
            Log.i(TAG, "restore: ${endWidth}x$endHeight at (${windowParams.x},${windowParams.y})")
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "restore from minimized failed", it) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installHangUpTouchListener() {
        val gestureDetector = GestureDetector(context, hangUpGestureListener)
        freeformView.setOnTouchListener { _, event ->
            runCatching {
                gestureDetector.onTouchEvent(event)
                if (event.action == MotionEvent.ACTION_UP) makeSureFreeformInScreen()
            }.onFailure { Log.e(TAG, "minimized gesture failed", it) }
            true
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
        if (isMorphActive()) return
        if (freeformConfig.isIconified) {
            animateRestoreFromIcon()
            return
        }
        val startX = windowParams.x
        // Save the user's real position, not the temporary keyboard lift.
        val startY = imeBaseY ?: windowParams.y
        currentIconRestorePosition().apply {
            x = startX
            y = startY
        }
        clearImeAdjustment(restorePosition = false)
        val size = iconifiedSize()
        val margin = ICON_EDGE_MARGIN_DP.dpToPx(context).roundToInt()
        val defaultX = defaultDisplayWidth / 2 - size / 2 - margin
        val defaultY = -(defaultDisplayHeight / 2 - size / 2) + statusBarHeight() + margin
        val maxX = max(0, defaultDisplayWidth / 2 - size / 2 - margin)
        val maxY = max(defaultY, defaultDisplayHeight / 2 - size / 2 - margin)
        val endX = (if (freeformConfig.inIconX != NO_HANG_UP_POSITION)
            freeformConfig.inIconX else defaultX).coerceIn(-maxX, maxX)
        val endY = (if (freeformConfig.inIconY != NO_HANG_UP_POSITION)
            freeformConfig.inIconY else defaultY).coerceIn(defaultY, maxY)

        animateWindowMorph(MorphIconMode.NONE, MORPH_ANIMATION_MS) {
            // Keep the window's look untouched until the copy covers it: removing the rounded
            // frame before the swap made the full window flash square at the start of the tap.
            freeformConfig.isIconified = true
            minimizedCloseView.visibility = View.GONE
            // Keep the TextureView attached and its surface alive: hiding it would release the
            // SurfaceTexture that backs the virtual display, and restoring would show black.
            iconView.visibility = View.VISIBLE
            iconView.alpha = 1f
            freeformView.alpha = 0f
            // The icon must not sit on the dark rounded content frame.
            freeformRootView.background = null
            freeformRootView.clipToOutline = false
            windowParams.flags =
                windowParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            topControlsView.visibility = View.GONE
            topControlsView.alpha = 1f
            topControlsView.layoutParams = topControlsView.layoutParams.apply {
                height = 0
            }
            bottomControlsView.visibility = View.GONE
            bottomControlsView.alpha = 1f
            bottomControlsView.layoutParams = bottomControlsView.layoutParams.apply {
                height = 0
            }
            freeformConfig.inIconX = endX
            freeformConfig.inIconY = endY
            freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
                width = size
                height = size
            }
            freeformRootView.requestLayout()
            windowParams.x = endX
            windowParams.y = endY
            clampIconifiedPosition()
            freeformConfig.inIconX = windowParams.x
            freeformConfig.inIconY = windowParams.y
            Log.i(TAG, "iconify: ${size}x$size at (${windowParams.x},${windowParams.y})")
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "iconify update failed", it) }
        }
    }

    /** Restore the full window from its floating app icon. Called in system handler. */
    private fun animateRestoreFromIcon() {
        freeformConfig.inIconX = windowParams.x
        freeformConfig.inIconY = windowParams.y
        val endWidth = freeformConfig.width
        val endHeight = freeformConfig.height
        val savedPosition = currentIconRestorePosition()
        // Iconified before a rotation: no coordinate exists for this orientation.
        val endX = if (savedPosition.isSet) savedPosition.x else 0
        val endY = if (savedPosition.isSet) savedPosition.y else 0

        animateWindowMorph(MorphIconMode.ICON_AT_START, MORPH_ANIMATION_MS) {
            // As with minimizing, keep the icon badge untouched until the copy covers it.
            applyControlScale()
            freeformConfig.isIconified = false
            windowParams.flags =
                windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            iconView.visibility = View.GONE
            iconView.alpha = 1f
            freeformView.alpha = 1f
            // Restore the rounded frame only behind the copy; showing it on the standalone
            // badge for a frame put a dark square around the icon before the grow started.
            freeformRootView.background = contentBackground
            freeformRootView.clipToOutline = true
            minimizedCloseView.visibility = View.GONE
            topControlsView.visibility = View.VISIBLE
            bottomControlsView.visibility = View.VISIBLE
            topControlsView.alpha = 1f
            bottomControlsView.alpha = 1f
            topControlsView.layoutParams = topControlsView.layoutParams.apply {
                height = controlStripHeight
            }
            bottomControlsView.layoutParams = bottomControlsView.layoutParams.apply {
                height = controlStripHeight
            }
            freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
                width = endWidth
                height = endHeight
            }
            freeformRootView.requestLayout()
            windowParams.x = endX
            windowParams.y = endY
            freeformView.setOnTouchListener(this@FreeformWindow)
            // Clamp now, while the frame is hidden; see animateRestoreFromHangUp.
            clampToSafeArea(endWidth, endHeight + controlStripHeight * 2)
            Log.i(TAG, "restore icon: ${endWidth}x$endHeight at (${windowParams.x},${windowParams.y})")
            runCatching { windowManager.updateViewLayout(freeformLayout, windowParams) }
                .onFailure { Log.e(TAG, "restore from icon failed", it) }
        }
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
        // A touch queued while the snapshot copy covers the window must not move the hidden frame.
        if (isMorphActive()) return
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
            // Shrink both axes by the same factor. Clamping width and height independently
            // changed the window's aspect ratio while the virtual display kept the old one, so
            // the app was stretched to fill the window. That is the "scales abnormally" state
            // seen after an app requested a shape larger than the current screen.
            val fit = min(
                maxWidth / layoutParams.width.toFloat(),
                maxHeight / layoutParams.height.toFloat()
            ).coerceAtMost(1f)
            val width = max(1, (layoutParams.width * fit).roundToInt())
            val height = max(1, (layoutParams.height * fit).roundToInt())
            freeformRootView.layoutParams = layoutParams.apply {
                this.width = width
                this.height = height
            }
            freeformConfig.width = width
            freeformConfig.height = height
            freeformRootView.requestLayout()
            // The controls follow the content scale for the smaller window.
            applyControlScale()
            // The display buffer has to match the new aspect ratio before the next frame,
            // otherwise the TextureView stretches the old buffer into the new window.
            updateHangUpSize()
            measureScale()
            resizeFreeformDisplay()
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
        // The host window changed size: shrink the floating controls to match before the pending
        // layout is measured.
        applyControlScale()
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

    /** Hide the floating frame while its expanding copy covers the screen during maximize. */
    internal fun hideFrameForMaximize() {
        if (!::freeformLayout.isInitialized) return
        freeformLayout.alpha = 0f
    }

    /** Put the floating frame back if the maximize animation was abandoned. */
    internal fun restoreFrameAfterMaximize() {
        if (!::freeformLayout.isInitialized) return
        freeformLayout.alpha = 1f
    }

    /**
     * Grow the floating window to fullscreen, then move its task back to the main display. The
     * task move happens only once the copy covers the whole screen, so the app never flashes at
     * its floating size on the way out.
     */
    fun maximizeToFullscreen() {
        val taskId = freeformTaskStackListener?.taskId ?: -1
        if (taskId == -1) {
            Log.e(TAG, "taskId is -1, cannot maximize")
            return
        }
        // The controls are still clickable while minimize/iconify animation runs, but maximizing
        // from a half-shrunk window would grow the wrong bounds.
        if (isMorphActive()) return
        if (exitOverlay != null) return
        if (!::freeformView.isInitialized || freeformView.width <= 0 || freeformView.height <= 0) {
            moveTaskToMainDisplay(taskId)
            return
        }
        val bitmap = runCatching { freeformView.bitmap }.getOrNull()
        if (bitmap == null) {
            Log.w(TAG, "no content snapshot; maximizing without the grow animation")
            moveTaskToMainDisplay(taskId)
            return
        }
        val location = IntArray(2)
        freeformView.getLocationOnScreen(location)
        // The app does not fill the physical display: the status and navigation bars keep their
        // own strips. Growing the copy to the full display made it overflow under the bars and
        // then snap back into the real app area once the task had moved.
        val insets = systemBarInsets()
        val targetLeft = insets.left
        val targetTop = insets.top
        val targetWidth = (defaultDisplayWidth - insets.left - insets.right).coerceAtLeast(1)
        val targetHeight = (defaultDisplayHeight - insets.top - insets.bottom).coerceAtLeast(1)
        val overlay = FreeformExitAnimation.showOverlay(
            this,
            bitmap,
            location[0],
            location[1],
            freeformView.width,
            freeformView.height,
            targetLeft,
            targetTop,
            targetWidth,
            targetHeight
        ) { moveTaskToMainDisplay(taskId) }
        if (overlay == null) {
            moveTaskToMainDisplay(taskId)
            return
        }
        exitOverlay = overlay
        if (!overlay.start()) {
            overlay.cancel()
            exitOverlay = null
            moveTaskToMainDisplay(taskId)
        }
    }

    private fun moveTaskToMainDisplay(taskId: Int) {
        postOnWorkerHandler {
            runCatching {
                // Entering freeform already marked these bits, but mark them again right before
                // the move so the app is never recreated when it leaves the floating window.
                ActivityRelaunchGuard.markDisplayMoveHandled(taskId)
                SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(
                    taskId, Display.DEFAULT_DISPLAY
                )
            }.onSuccess {
                // Let the app paint its fullscreen frame before fading the copy away.
                postOnHandler { exitOverlay?.reveal() }
            }.onFailure { error ->
                Log.e(TAG, "moveRootTaskToDisplay failed", error)
                postOnHandler {
                    exitOverlay?.cancel()
                    exitOverlay = null
                    if (::freeformLayout.isInitialized) freeformLayout.alpha = 1f
                }
            }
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
        handler.removeCallbacks(entryAnimationTimeout)
        stopImeMonitor()
        handler.post {
            runCatching {
                cancelWindowMorph(finish = false)
                entryOverlay?.cancel()
                entryOverlay = null
                val exit = exitOverlay
                if (exit != null && !exit.isFinishing) {
                    exit.cancel()
                    exitOverlay = null
                }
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

    /**
     * A launch aimed at this window's display was refused or rerouted by the system. The floating
     * frame has no app to show, so close it. When the launch failed outright, reopen the app on
     * the main display so the user still gets what they tapped; a rerouted launch is already
     * visible there and must not be started twice.
     */
    fun onFreeformLaunchRejected(reason: String, openOnMainDisplay: Boolean) {
        if (destroyed.get()) return
        Log.i(TAG, "onFreeformLaunchRejected: $reason, openOnMainDisplay=$openOnMainDisplay")
        if (openOnMainDisplay) {
            // Hide the empty frame before the fullscreen app paints, so it does not cover it.
            if (::freeformLayout.isInitialized) {
                runCatching {
                    freeformLayout.alpha = 0f
                    windowParams.flags = windowParams.flags or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    windowManager.updateViewLayout(freeformLayout, windowParams)
                }.onFailure { Log.e(TAG, "could not hide the empty frame", it) }
            }
            runCatching {
                YSFreeformServiceHolder.startApp(context, appConfig, Display.DEFAULT_DISPLAY)
            }.onFailure { Log.e(TAG, "main-display launch fallback failed", it) }
        }
        destroy(reason)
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
        handler.removeCallbacks(entryAnimationTimeout)
        stopImeMonitor()
        handler.post {
            cancelWindowMorph(finish = false)
            entryOverlay?.cancel()
            entryOverlay = null
            val exit = exitOverlay
            if (exit != null && !exit.isFinishing) {
                exit.cancel()
                exitOverlay = null
            }
        }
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
