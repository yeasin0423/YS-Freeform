package com.ys.freeform.server;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.ServiceManager;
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
 * there: {@link #refreshSettings()} runs on the UI service handler and publishes the values the
 * filter needs. If anything goes wrong the event is forwarded and the stream is reset, which keeps
 * input working even in a partially broken state.
 */
public final class FreeformInputFilter extends IInputFilter.Stub {
    private static final String TAG = "YS-Freeform/InputFilter";

    private static final long SETTINGS_REFRESH_MS = 1000L;
    // Ignore a second swipe shortly after a successful one: the task/display transition is still
    // running, and a second window would otherwise replace the first one immediately.
    private static final long TRIGGER_COOLDOWN_MS = 800L;
    // Horizontal slack allowed for a swipe that is otherwise mostly vertical.
    private static final float HORIZONTAL_SLACK_DP = 24f;
    private static final float HORIZONTAL_SLACK_FRACTION = 0.4f;
    // A pointer moving back down by this much means the user is scrolling, not floating.
    private static final float REVERSE_SLOP_DP = 12f;
    // Give up if the fingers stay on the screen without making upward progress. This keeps a
    // three-finger long press from being swallowed while still allowing a slow swipe to finish.
    private static final long STALL_TIMEOUT_MS = 220L;
    private static final float PROGRESS_EPSILON_PX = 1f;

    private static final int DECISION_KEEP = 0;
    private static final int DECISION_CONSUME = 1;
    private static final int DECISION_REPLAY = 2;

    private static volatile FreeformInputFilter installed;

    private final Context context;
    private final Handler handler;
    private final Runnable trigger;

    private volatile IInputFilterHost host;

    // Refreshed on the UI handler, never on the dispatcher thread.
    private volatile boolean gestureEnabled = FreeformSettings.DEFAULT_GESTURE_ENABLED;
    private volatile int requiredPointers = FreeformSettings.DEFAULT_GESTURE_POINTERS;
    private volatile int distanceDp = FreeformSettings.DEFAULT_GESTURE_DISTANCE_DP;
    private volatile int durationMs = FreeformSettings.DEFAULT_GESTURE_DURATION_MS;
    private volatile float density = 1f;

    private final SparseArray<float[]> pointerDowns = new SparseArray<>();
    private final ArrayList<HeldEvent> heldEvents = new ArrayList<>();

    private int streamDeviceId = -1;
    private boolean tracking;
    private boolean holding;
    private boolean consuming;
    private MotionEvent cancelPrefix;
    private int cancelPrefixFlags;
    private long holdStartTime;
    private long lastProgressTime;
    private float bestUpward;
    private long lastTriggerTime = -TRIGGER_COOLDOWN_MS;

    private FreeformInputFilter(Context context, Handler handler, Runnable trigger) {
        this.context = context;
        this.handler = handler;
        this.trigger = trigger;
    }

    /**
     * Installs the filter once. Returns false when the local window manager is not published yet
     * or when another filter (for example an accessibility filter) is already installed; the
     * caller then falls back to the monitor-based detector.
     */
    public static synchronized boolean install(Context context, Handler handler, Runnable trigger) {
        if (installed != null) return true;

        Object windowManager;
        try {
            windowManager = LocalServices.getService(WindowManagerInternal.class);
        } catch (Throwable error) {
            Log.w(TAG, "could not resolve the window manager local service", error);
            return false;
        }
        if (windowManager == null) {
            Log.w(TAG, "window manager local service is not available yet");
            return false;
        }
        if (hasExistingInputFilter(windowManager)) {
            Log.w(TAG, "another input filter is installed; not replacing it");
            return false;
        }

        FreeformInputFilter filter = new FreeformInputFilter(context, handler, trigger);
        try {
            Method setter = windowManager.getClass()
                    .getMethod("setInputFilter", IInputFilter.class);
            setter.setAccessible(true);
            setter.invoke(windowManager, filter);
            installed = filter;
            filter.startRefreshing();
            Log.i(TAG, "input filter installed; the three-finger swipe will be consumed");
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "could not install the input filter", error);
            return false;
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
            event.recycle();
        }
    }

    private static boolean isTouchscreenOnDefaultDisplay(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_TOUCHSCREEN)
                != InputDevice.SOURCE_TOUCHSCREEN) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return event.getDisplayId() == Display.DEFAULT_DISPLAY;
        }
        return true;
    }

    private void handleTouch(MotionEvent event, int policyFlags) {
        final int action = event.getActionMasked();

        if (consuming) {
            // The app already received ACTION_CANCEL; swallow the rest of the physical stream.
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                resetStream();
            }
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

        if (tracking && event.getDeviceId() != streamDeviceId
                && action != MotionEvent.ACTION_DOWN) {
            // A second touch device is active; keep its stream away from the gesture state.
            forward(event, policyFlags);
            return;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                resetStream();
                tracking = true;
                streamDeviceId = event.getDeviceId();
                pointerDowns.put(event.getPointerId(0),
                        new float[]{event.getX(0), event.getY(0)});
                forward(event, policyFlags);
                break;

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
                    // A finger leaving before the swipe completes is not our gesture.
                    if (decide(event) != DECISION_CONSUME) replayHeld();
                } else {
                    forward(event, policyFlags);
                }
                break;

            case MotionEvent.ACTION_UP:
                if (holding) {
                    buffer(event, policyFlags);
                    if (decide(event) != DECISION_CONSUME) {
                        replayHeld();
                    }
                    resetStream();
                } else {
                    forward(event, policyFlags);
                    resetStream();
                }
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

    private void beginHold(MotionEvent event, int policyFlags) {
        holding = true;
        holdStartTime = event.getEventTime();
        lastProgressTime = holdStartTime;
        bestUpward = 0f;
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

        if (upward >= distanceDp * density && Math.abs(travelX) <= maxHorizontal) {
            return DECISION_CONSUME;
        }
        if (Math.abs(travelX) > maxHorizontal) return DECISION_REPLAY;
        if (-upward > REVERSE_SLOP_DP * density) return DECISION_REPLAY;
        if (elapsed > durationMs) return DECISION_REPLAY;

        if (upward > bestUpward + PROGRESS_EPSILON_PX) {
            bestUpward = upward;
            lastProgressTime = event.getEventTime();
        } else if (event.getEventTime() - lastProgressTime > STALL_TIMEOUT_MS) {
            return DECISION_REPLAY;
        }
        return DECISION_KEEP;
    }

    private void consume(MotionEvent event) {
        holding = false;
        consuming = true;
        recycleHeld();

        MotionEvent prefix = cancelPrefix;
        cancelPrefix = null;
        if (prefix != null) {
            MotionEvent cancel = MotionEvent.obtain(prefix);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            forward(cancel, cancelPrefixFlags);
            cancel.recycle();
            prefix.recycle();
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
        handler.post(new Runnable() {
            @Override
            public void run() {
                refreshSettings();
                if (installed == FreeformInputFilter.this) {
                    handler.postDelayed(this, SETTINGS_REFRESH_MS);
                }
            }
        });
    }

    /** True when accessibility or another system component already owns the single filter slot. */
    private static boolean hasExistingInputFilter(Object windowManager) {
        Object inputManager = null;
        Object wms = readField(windowManager, "this$0");
        if (wms != null) inputManager = readField(wms, "mInputManager");
        if (inputManager == null) {
            IBinder binder = ServiceManager.getService(Context.INPUT_SERVICE);
            if (binder != null && !binder.getClass().getName().contains("$Proxy")) {
                inputManager = binder;
            }
        }
        if (inputManager == null) {
            // The binder is remote and the local InputManagerService could not be reached. Do not
            // risk replacing an accessibility filter we cannot see.
            Log.w(TAG, "could not inspect the current input filter");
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
        return false;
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
