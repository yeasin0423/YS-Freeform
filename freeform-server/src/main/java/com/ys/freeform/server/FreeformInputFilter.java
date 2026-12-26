package com.ys.freeform.server;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.IInputFilter;
import android.view.IInputFilterHost;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import com.android.server.LocalServices;
import com.android.server.wm.WindowManagerInternal;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * Sits in the input pipeline and keeps the three-finger freeform gesture away from the app.
 *
 * <p>{@code InputManagerService.setInputFilter} makes the dispatcher hand every device event to
 * this filter instead of enqueuing it. We forward events unchanged until the configured number of
 * fingers is down; at that point the stream is buffered so movement can be scored as the gesture
 * without the app seeing it. A matching upward swipe ends the app's stream with
 * {@code ACTION_CANCEL} and starts the freeform transition. Anything that is not the gesture
 * (pinch, three-finger scroll, tap, hold) is replayed in order and continues normally.
 *
 * <p>The filter runs on the input dispatcher thread, so it reads no settings and does no I/O
 * there: a settings observer on the UI service handler publishes updated values for the filter
 * whenever the user changes them. If anything goes wrong the event is forwarded and the stream is
 * reset, which keeps input working even in a partially broken state.
 */
public final class FreeformInputFilter extends IInputFilter.Stub {
    private static final String TAG = "YS-Freeform/InputFilter";

    // Ignore a second swipe shortly after a successful one: the task/display transition is still
    // running, and a second window would otherwise replace the first one immediately.
    private static final long TRIGGER_COOLDOWN_MS = 800L;
    // Horizontal slack allowed for a swipe that is otherwise mostly vertical.
    private static final float HORIZONTAL_SLACK_DP = 24f;
    private static final float HORIZONTAL_SLACK_FRACTION = 0.4f;
    // A pointer moving back down by this much means the user is scrolling, not floating.
    private static final float REVERSE_SLOP_DP = 12f;
    // Horizontal/vertical travel before a buffered sidebar-band touch is classified as a swipe,
    // scroll, or tap. Matches the sidebar overlay's ViewConfiguration touch slop.
    private static final float SIDEBAR_SLOP_DP = 8f;

    private static final int DECISION_KEEP = 0;
    private static final int DECISION_CONSUME = 1;
    private static final int DECISION_REPLAY = 2;

    /** {@link #install} result: the filter is running. */
    public static final int INSTALLED = 1;
    /** {@link #install} result: the input or window service is not published yet; retry. */
    public static final int RETRY = 0;
    /**
     * {@link #install} result: another component (usually accessibility) owns the single filter
     * slot, so the caller must fall back to the monitor. Never replace that filter.
     */
    public static final int BLOCKED = -1;

    private static volatile FreeformInputFilter installed;

    private final Context context;
    private final Handler handler;
    private final Runnable trigger;
    /** Runs on the UI handler when an edge swipe beside the sidebar handle is consumed. */
    private final Runnable sidebarTrigger;
    /** Runs on the UI handler when another component replaces this filter. */
    private final Runnable onLost;
    /** {@code MotionEvent.getDisplayId()} is hidden from the public SDK, so resolve it once. */
    private final Method displayIdMethod;
    private final ContentObserver settingsObserver;
    private final ArrayList<Uri> observedSettings = new ArrayList<>();
    private boolean observingSettings;

    private volatile IInputFilterHost host;

    // Refreshed on the UI handler, never on the dispatcher thread.
    private volatile boolean gestureEnabled = FreeformSettings.DEFAULT_GESTURE_ENABLED;
    private volatile int requiredPointers = FreeformSettings.DEFAULT_GESTURE_POINTERS;
    private volatile int distanceDp = FreeformSettings.DEFAULT_GESTURE_DISTANCE_DP;
    private volatile int durationMs = FreeformSettings.DEFAULT_GESTURE_DURATION_MS;
    private volatile float density = 1f;

    private final SparseArray<float[]> pointerDowns = new SparseArray<>();
    private final ArrayList<HeldEvent> heldEvents = new ArrayList<>();
    // Single-finger touches that start in the extra edge band beside the sidebar handle are held
    // briefly until their direction is known. Taps and vertical scrolls are replayed unchanged;
    // an inward horizontal swipe is consumed so SystemUI's back detector never sees it.
    private final ArrayList<HeldEvent> sidebarHeldEvents = new ArrayList<>();
    private boolean sidebarHolding;
    private int sidebarSide = SidebarEdgeGesture.SIDE_NONE;
    private float sidebarDownX;
    private float sidebarDownY;

    private int streamDeviceId = -1;
    private boolean tracking;
    private boolean holding;
    private boolean consuming;
    private MotionEvent cancelPrefix;
    private int cancelPrefixFlags;
    private long holdStartTime;
    private long lastTriggerTime = -TRIGGER_COOLDOWN_MS;

    private FreeformInputFilter(
            Context context, Handler handler, Runnable trigger, Runnable sidebarTrigger,
            Runnable onLost) {
        this.context = context;
        this.handler = handler;
        this.trigger = trigger;
        this.sidebarTrigger = sidebarTrigger;
        this.onLost = onLost;
        this.displayIdMethod = findDisplayIdMethod();
        this.settingsObserver = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                refreshSettings();
            }
        };
    }

    private static Method findDisplayIdMethod() {
        try {
            Method method = MotionEvent.class.getMethod("getDisplayId");
            method.setAccessible(true);
            return method;
        } catch (Throwable error) {
            // Present since Android 10; assume the phone's own display if an OEM removed it.
            Log.w(TAG, "MotionEvent.getDisplayId is not available; assuming the default display",
                    error);
            return null;
        }
    }

    /**
     * Installs the filter once. Returns {@link #INSTALLED}, {@link #RETRY} when the local window
     * manager is not published yet, or {@link #BLOCKED} when another filter (for example an
     * accessibility filter) already owns the slot.
     */
    public static synchronized int install(
            Context context, Handler handler, Runnable trigger, Runnable sidebarTrigger,
            Runnable onLost) {
        if (installed != null) return INSTALLED;

        Object windowManager;
        try {
            windowManager = LocalServices.getService(WindowManagerInternal.class);
        } catch (Throwable error) {
            Log.w(TAG, "could not resolve the window manager local service", error);
            return RETRY;
        }
        if (windowManager == null) {
            Log.w(TAG, "window manager local service is not available yet");
            return RETRY;
        }
        if (hasExistingInputFilter(windowManager)) {
            Log.w(TAG, "another input filter is installed; not replacing it");
            return BLOCKED;
        }

        FreeformInputFilter filter = new FreeformInputFilter(
                context, handler, trigger, sidebarTrigger, onLost);
        // install() runs on the UI handler, so the settings read is safe here. Doing it before the
        // filter is enabled means the very first event already sees the user's real pointer count
        // and distance instead of the fallback values.
        filter.refreshSettings();
        try {
            Method setter = windowManager.getClass()
                    .getMethod("setInputFilter", IInputFilter.class);
            setter.setAccessible(true);
            setter.invoke(windowManager, filter);
            installed = filter;
            filter.startRefreshing();
            Log.i(TAG, "input filter installed; the three-finger swipe will be consumed");
            return INSTALLED;
        } catch (Throwable error) {
            Log.w(TAG, "could not install the input filter", error);
            return RETRY;
        }
    }

    public static boolean isInstalled() {
        return installed != null;
    }

    @Override
    public void install(IInputFilterHost host) {
        this.host = host;
    }

    @Override
    public void uninstall() {
        host = null;
        if (installed == this) {
            // Accessibility can install its filter after boot and take the single slot from us.
            // Fall back to the monitor instead of silently losing the gesture.
            installed = null;
            stopRefreshing();
            resetStream();
            Log.w(TAG, "input filter was replaced; re-evaluating gesture detection");
            handler.post(onLost);
        }
    }

    @Override
    public void filterInputEvent(InputEvent event, int policyFlags) {
        try {
            if (event instanceof MotionEvent && isTouchscreenOnDefaultDisplay((MotionEvent) event)) {
                handleTouch((MotionEvent) event, policyFlags);
            } else {
                forward(event, policyFlags);
            }
        } catch (Throwable error) {
            Log.w(TAG, "filtering failed; forwarding the event", error);
            forward(event, policyFlags);
            resetStream();
        } finally {
            // InputManagerService.filterInputEvent() hands ownership of the event to the filter.
            // InputEvent.recycle() is hidden from the public SDK, but MotionEvent exposes its own
            // public recycle() and KeyEvent now holds no native memory, so the GC can take it.
            if (event instanceof MotionEvent) {
                ((MotionEvent) event).recycle();
            }
        }
    }

    private boolean isTouchscreenOnDefaultDisplay(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_TOUCHSCREEN)
                != InputDevice.SOURCE_TOUCHSCREEN) {
            return false;
        }
        Method method = displayIdMethod;
        if (method == null) return true;
        try {
            return ((Integer) method.invoke(event)).intValue() == Display.DEFAULT_DISPLAY;
        } catch (Throwable error) {
            Log.w(TAG, "could not read the input display", error);
            return true;
        }
    }

    private void handleTouch(MotionEvent event, int policyFlags) {
        final int action = event.getActionMasked();

        if (consuming) {
            // The app already received ACTION_CANCEL; swallow the rest of that physical stream.
            if (event.getDeviceId() != streamDeviceId) {
                forward(event, policyFlags);
                return;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                resetStream();
            }
            return;
        }

        if (sidebarHolding) {
            if (event.getDeviceId() != streamDeviceId) {
                forward(event, policyFlags);
                return;
            }
            if (handleSidebarTouch(event, policyFlags)) {
                return;
            }
        }

        if (action == MotionEvent.ACTION_DOWN) {
            resetStream();
            tracking = true;
            streamDeviceId = event.getDeviceId();
            pointerDowns.put(event.getPointerId(0),
                    new float[]{event.getX(0), event.getY(0)});
            if (beginSidebarHold(event, policyFlags)) {
                return;
            }
            forward(event, policyFlags);
            return;
        }

        if (!gestureEnabled) {
            if (holding) replayHeld();
            forward(event, policyFlags);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                resetStream();
            }
            return;
        }

        if (tracking && event.getDeviceId() != streamDeviceId) {
            // A second touch device is active. Do not disturb the tracked stream: its buffered
            // events would otherwise be lost and the app would see a truncated gesture.
            forward(event, policyFlags);
            return;
        }

        switch (action) {
            case MotionEvent.ACTION_POINTER_DOWN:
                if (!tracking) {
                    forward(event, policyFlags);
                    break;
                }
                int downIndex = event.getActionIndex();
                pointerDowns.put(event.getPointerId(downIndex),
                        new float[]{event.getX(downIndex), event.getY(downIndex)});
                if (holding) {
                    if (event.getPointerCount() > requiredPointers) {
                        // More fingers than the configured gesture: not ours.
                        replayHeld();
                        forward(event, policyFlags);
                    } else {
                        buffer(event, policyFlags);
                        decide(event);
                    }
                } else if (event.getPointerCount() == requiredPointers) {
                    beginHold(event, policyFlags);
                } else {
                    forward(event, policyFlags);
                }
                break;

            case MotionEvent.ACTION_MOVE:
                if (holding) {
                    buffer(event, policyFlags);
                    decide(event);
                } else {
                    forward(event, policyFlags);
                }
                break;

            case MotionEvent.ACTION_POINTER_UP:
                if (holding) {
                    buffer(event, policyFlags);
                    // A finger leaving before the swipe completes is not our gesture, so decide()
                    // replays the buffered stream and the app continues normally.
                    decide(event);
                } else {
                    forward(event, policyFlags);
                }
                break;

            case MotionEvent.ACTION_UP:
                if (holding) {
                    buffer(event, policyFlags);
                    decide(event);
                } else {
                    forward(event, policyFlags);
                }
                resetStream();
                break;

            case MotionEvent.ACTION_CANCEL:
                if (holding) {
                    buffer(event, policyFlags);
                    replayHeld();
                } else {
                    forward(event, policyFlags);
                }
                resetStream();
                break;

            default:
                forward(event, policyFlags);
                break;
        }
    }

    private boolean beginSidebarHold(MotionEvent event, int policyFlags) {
        final int side = SidebarEdgeGesture.sideAt(event.getX(), event.getY());
        if (side == SidebarEdgeGesture.SIDE_NONE) return false;
        sidebarHolding = true;
        sidebarSide = side;
        sidebarDownX = event.getX();
        sidebarDownY = event.getY();
        bufferSidebar(event, policyFlags);
        return true;
    }

    /**
     * Keeps a swipe that starts in the extra edge band away from SystemUI's back detector, while
     * replaying taps and vertical scrolls to the app once the touch is clearly not a sidebar swipe.
     *
     * @return true when the event was fully handled and must not be processed by the normal
     *     three-finger filter state machine. False means a second pointer arrived, the buffered
     *     single-finger events were replayed, and the current event should continue normally.
     */
    private boolean handleSidebarTouch(MotionEvent event, int policyFlags) {
        final int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_MOVE:
                bufferSidebar(event, policyFlags);
                if (isSidebarSwipe(event)) {
                    consumeSidebarSwipe(false);
                } else if (beyondSidebarSlop(event)) {
                    // Not horizontal-inward: let the app see the tap/scroll stream unchanged.
                    replaySidebarHeld();
                }
                return true;

            case MotionEvent.ACTION_UP:
                bufferSidebar(event, policyFlags);
                if (isSidebarSwipe(event)) {
                    consumeSidebarSwipe(true);
                } else {
                    replaySidebarHeld();
                }
                resetStream();
                return true;

            case MotionEvent.ACTION_CANCEL:
                recycleSidebarHeld();
                resetStream();
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
                // A second finger means this is no longer a single-finger sidebar swipe.
                replaySidebarHeld();
                return false;

            default:
                recycleSidebarHeld();
                sidebarHolding = false;
                sidebarSide = SidebarEdgeGesture.SIDE_NONE;
                return false;
        }
    }

    private boolean isSidebarSwipe(MotionEvent event) {
        final float dx = event.getX() - sidebarDownX;
        final float dy = event.getY() - sidebarDownY;
        final float slop = SIDEBAR_SLOP_DP * density;
        return Math.abs(dx) > slop
                && Math.abs(dx) > Math.abs(dy)
                && SidebarEdgeGesture.isInward(sidebarSide, dx);
    }

    private boolean beyondSidebarSlop(MotionEvent event) {
        final float dx = event.getX() - sidebarDownX;
        final float dy = event.getY() - sidebarDownY;
        final float slop = SIDEBAR_SLOP_DP * density;
        return Math.abs(dx) > slop || Math.abs(dy) > slop;
    }

    private void consumeSidebarSwipe(boolean finished) {
        recycleSidebarHeld();
        sidebarHolding = false;
        sidebarSide = SidebarEdgeGesture.SIDE_NONE;
        if (!finished) {
            // The app never received ACTION_DOWN, so no cancel is needed; just swallow the rest
            // of this physical stream until the finger lifts.
            consuming = true;
        }
        handler.post(sidebarTrigger);
        Log.i(TAG, "consumed edge swipe beside the sidebar handle");
    }

    private void bufferSidebar(MotionEvent event, int policyFlags) {
        sidebarHeldEvents.add(new HeldEvent(MotionEvent.obtain(event), policyFlags));
    }

    private void replaySidebarHeld() {
        for (HeldEvent held : sidebarHeldEvents) {
            forward(held.event, held.policyFlags);
        }
        recycleSidebarHeld();
        sidebarHolding = false;
        sidebarSide = SidebarEdgeGesture.SIDE_NONE;
    }

    private void recycleSidebarHeld() {
        for (HeldEvent held : sidebarHeldEvents) {
            held.event.recycle();
        }
        sidebarHeldEvents.clear();
    }

    private void beginHold(MotionEvent event, int policyFlags) {
        holding = true;
        holdStartTime = event.getEventTime();
        cancelPrefix = buildPrefixCancel(event);
        cancelPrefixFlags = policyFlags;
        // Buffer the pointer-down too, so a replay contains a complete stream.
        buffer(event, policyFlags);
        decide(event);
    }

    private int decide(MotionEvent event) {
        int decision = evaluate(event);
        if (decision == DECISION_CONSUME) {
            consume(event);
        } else if (decision == DECISION_REPLAY) {
            replayHeld();
        }
        return decision;
    }

    private int evaluate(MotionEvent event) {
        if (!holding) return DECISION_REPLAY;
        if (event.getPointerCount() != requiredPointers) return DECISION_REPLAY;

        float sumX = 0f;
        float sumY = 0f;
        int samples = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            float[] down = pointerDowns.get(event.getPointerId(i));
            if (down == null) continue;
            sumX += event.getX(i) - down[0];
            sumY += event.getY(i) - down[1];
            samples++;
        }
        if (samples < requiredPointers) return DECISION_REPLAY;

        final float travelX = sumX / samples;
        final float upward = -(sumY / samples);
        final float maxHorizontal = Math.max(
                HORIZONTAL_SLACK_DP * density,
                Math.max(0f, upward) * HORIZONTAL_SLACK_FRACTION);
        final long elapsed = event.getEventTime() - holdStartTime;

        // Match the monitor's precedence: an over-long gesture is not ours even if it covered the
        // distance in one late jump.
        if (elapsed > durationMs) return DECISION_REPLAY;
        if (upward >= distanceDp * density && Math.abs(travelX) <= maxHorizontal) {
            return DECISION_CONSUME;
        }
        if (Math.abs(travelX) > maxHorizontal) return DECISION_REPLAY;
        if (-upward > REVERSE_SLOP_DP * density) return DECISION_REPLAY;
        return DECISION_KEEP;
    }

    private void consume(MotionEvent event) {
        holding = false;
        consuming = true;
        recycleHeld();

        // cancelPrefix was built as ACTION_CANCEL for exactly the pointers the app has seen.
        MotionEvent cancel = cancelPrefix;
        cancelPrefix = null;
        if (cancel != null) {
            forward(cancel, cancelPrefixFlags);
            cancel.recycle();
        }

        final long now = event.getEventTime();
        if (now - lastTriggerTime < TRIGGER_COOLDOWN_MS) return;
        lastTriggerTime = now;
        handler.post(trigger);
        Log.i(TAG, "consumed the three-finger swipe");
    }

    /**
     * Builds a cancel for the pointers the app has already been told about. The pointer that
     * triggered the hold is the one described by ACTION_POINTER_DOWN's action index, so it must
     * be left out: the app never saw it go down.
     */
    private static MotionEvent buildPrefixCancel(MotionEvent event) {
        final int count = event.getPointerCount();
        final int skip = event.getActionIndex();
        if (count <= 1 || skip < 0 || skip >= count) return null;

        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count - 1];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count - 1];
        int out = 0;
        for (int i = 0; i < count; i++) {
            if (i == skip) continue;
            MotionEvent.PointerProperties property = new MotionEvent.PointerProperties();
            event.getPointerProperties(i, property);
            MotionEvent.PointerCoords coord = new MotionEvent.PointerCoords();
            event.getPointerCoords(i, coord);
            properties[out] = property;
            coords[out] = coord;
            out++;
        }
        return MotionEvent.obtain(
                event.getDownTime(), event.getEventTime(), MotionEvent.ACTION_CANCEL,
                out, properties, coords, event.getMetaState(), event.getButtonState(),
                event.getXPrecision(), event.getYPrecision(), event.getDeviceId(),
                event.getEdgeFlags(), event.getSource(), event.getFlags());
    }

    private void buffer(MotionEvent event, int policyFlags) {
        heldEvents.add(new HeldEvent(MotionEvent.obtain(event), policyFlags));
    }

    private void replayHeld() {
        for (HeldEvent held : heldEvents) {
            forward(held.event, held.policyFlags);
        }
        recycleHeld();
        holding = false;
        releaseCancelPrefix();
    }

    private void recycleHeld() {
        for (HeldEvent held : heldEvents) {
            held.event.recycle();
        }
        heldEvents.clear();
    }

    private void forward(InputEvent event, int policyFlags) {
        IInputFilterHost target = host;
        if (target == null) return;
        try {
            target.sendInputEvent(event, policyFlags);
        } catch (Throwable error) {
            Log.w(TAG, "could not forward an input event", error);
        }
    }

    private void resetStream() {
        recycleHeld();
        recycleSidebarHeld();
        sidebarHolding = false;
        sidebarSide = SidebarEdgeGesture.SIDE_NONE;
        tracking = false;
        holding = false;
        consuming = false;
        streamDeviceId = -1;
        pointerDowns.clear();
        releaseCancelPrefix();
    }

    private void releaseCancelPrefix() {
        MotionEvent prefix = cancelPrefix;
        cancelPrefix = null;
        if (prefix != null) prefix.recycle();
    }

    private void refreshSettings() {
        try {
            gestureEnabled = FreeformSettings.isGestureEnabled(context);
            requiredPointers = FreeformSettings.gesturePointers(context);
            distanceDp = FreeformSettings.gestureDistanceDp(context);
            durationMs = FreeformSettings.gestureDurationMs(context);
            density = context.getResources().getDisplayMetrics().density;
        } catch (Throwable error) {
            Log.w(TAG, "could not refresh the gesture settings", error);
        }
    }

    private void startRefreshing() {
        if (observingSettings) return;
        refreshSettings();
        try {
            ContentResolver resolver = context.getContentResolver();
            if (observedSettings.isEmpty()) {
                observedSettings.add(Settings.Global.getUriFor(
                        FreeformSettings.KEY_GESTURE_ENABLED));
                observedSettings.add(Settings.Global.getUriFor(
                        FreeformSettings.KEY_GESTURE_POINTERS));
                observedSettings.add(Settings.Global.getUriFor(
                        FreeformSettings.KEY_GESTURE_DISTANCE_DP));
                observedSettings.add(Settings.Global.getUriFor(
                        FreeformSettings.KEY_GESTURE_DURATION_MS));
            }
            for (Uri uri : observedSettings) {
                resolver.registerContentObserver(uri, false, settingsObserver);
            }
            observingSettings = true;
        } catch (Throwable error) {
            Log.w(TAG, "could not observe the gesture settings", error);
            stopRefreshing();
        }
    }

    private void stopRefreshing() {
        if (observedSettings.isEmpty()) return;
        observingSettings = false;
        try {
            context.getContentResolver().unregisterContentObserver(settingsObserver);
        } catch (Throwable error) {
            Log.w(TAG, "could not stop observing the gesture settings", error);
        }
    }

    /**
     * True when accessibility or another system component already owns the single filter slot.
     * Returns true when that cannot be determined, because replacing an unseen filter could break
     * the user's accessibility setup.
     */
    private static boolean hasExistingInputFilter(Object windowManager) {
        Object wms = readField(windowManager, "this$0");
        Object inputManager = readField(wms, "mInputManager");
        if (inputManager == null) {
            Log.w(TAG, "could not reach the input manager to inspect the filter slot");
            return true;
        }
        for (Class<?> type = inputManager.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField("mInputFilter");
                field.setAccessible(true);
                return field.get(inputManager) != null;
            } catch (NoSuchFieldException ignored) {
                // Try the superclass.
            } catch (Throwable error) {
                Log.w(TAG, "could not inspect the current input filter", error);
                return true;
            }
        }
        Log.w(TAG, "input manager has no mInputFilter field");
        return true;
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // Try the superclass.
            } catch (Throwable error) {
                Log.w(TAG, "could not read " + name, error);
                return null;
            }
        }
        return null;
    }

    private static final class HeldEvent {
        final MotionEvent event;
        final int policyFlags;

        HeldEvent(MotionEvent event, int policyFlags) {
            this.event = event;
            this.policyFlags = policyFlags;
        }
    }
}
