package com.ys.freeform.server;

import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.InputChannel;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.InputEventReceiver;
import android.view.InputMonitor;
import android.view.MotionEvent;

import java.util.Arrays;

/**
 * Fallback detector for the default display: watches for a multi-finger upward swipe and asks the
 * UI service to move the foreground app into freeform.
 *
 * The primary path is {@link FreeformInputFilter}, which receives the stream before dispatch and
 * can keep the gesture away from the app. The monitor is used only when another component already
 * owns the single input-filter slot. Here the stream is a copy of the dispatch, so the app
 * underneath still receives the same gesture; that limitation is preferable to disabling the
 * user's accessibility input filter.
 */
public final class FreeformGestureMonitor {
    private static final String TAG = "YS-Freeform/GestureMonitor";
    private static final String MONITOR_NAME = "ys-freeform-gesture";
    // Ignore a second swipe shortly after a successful one: the app/display transition is still
    // running, and a second window would otherwise replace the first one immediately.
    private static final long TRIGGER_COOLDOWN_MS = 800L;
    // Horizontal slack allowed for a swipe that is otherwise mostly vertical.
    private static final float HORIZONTAL_SLACK_DP = 24f;
    private static final float HORIZONTAL_SLACK_FRACTION = 0.4f;

    private static FreeformGestureMonitor instance;

    private final Context context;
    private final Handler handler;
    private final YSFreeformUIService uiService;

    private InputMonitor inputMonitor;
    private Receiver receiver;
    private long lastTriggerTime = -TRIGGER_COOLDOWN_MS;

    // Per-pointer {downX, downY, lastX, lastY}. The monitor never sees the same gesture twice,
    // so a small SparseArray is enough.
    private final SparseArray<float[]> pointers = new SparseArray<>();
    private int[] trackedIds = new int[0];
    private int trackedCount;
    private int maxPointers;
    private long trackingStart;
    private boolean tracking;
    private boolean touchGesture;

    private FreeformGestureMonitor(Context context, Handler handler, YSFreeformUIService uiService) {
        this.context = context;
        this.handler = handler;
        this.uiService = uiService;
    }

    /**
     * Starts the monitor once. Returns false when the input service is not available yet, so the
     * caller can retry; a monitor that is already running returns true.
     */
    public static synchronized boolean start(
            Context context, Handler handler, YSFreeformUIService uiService) {
        if (instance != null && instance.receiver != null) return true;
        if (instance == null) {
            instance = new FreeformGestureMonitor(context, handler, uiService);
        }
        instance.open();
        return instance.receiver != null;
    }

    public static synchronized boolean isRunning() {
        return instance != null && instance.receiver != null;
    }

    private void open() {
        if (receiver != null) return;
        SystemServiceHolder.init();
        if (SystemServiceHolder.inputManagerService == null) return;
        try {
            IBinder token = new Binder();
            inputMonitor = SystemServiceHolder.inputManagerService.monitorGestureInput(
                    token, MONITOR_NAME, Display.DEFAULT_DISPLAY);
        } catch (Throwable error) {
            Log.e(TAG, "monitorGestureInput failed", error);
            inputMonitor = null;
        }
        if (inputMonitor == null) {
            // Either the input service is still starting or MONITOR_INPUT was denied. The caller
            // owns the retry loop so this cannot stack two monitors.
            Log.w(TAG, "monitorGestureInput returned null");
            return;
        }
        try {
            receiver = new Receiver(inputMonitor.getInputChannel(), handler.getLooper());
            Log.i(TAG, "gesture monitor started on display " + Display.DEFAULT_DISPLAY);
        } catch (Throwable error) {
            Log.e(TAG, "could not open the gesture input channel", error);
            disposeMonitor();
        }
    }

    private void disposeMonitor() {
        if (inputMonitor != null) {
            try {
                inputMonitor.dispose();
            } catch (Throwable ignored) {
            }
            inputMonitor = null;
        }
    }

    private final class Receiver extends InputEventReceiver {
        Receiver(InputChannel inputChannel, Looper looper) {
            super(inputChannel, looper);
        }

        @Override
        public void onInputEvent(InputEvent event) {
            boolean triggered = false;
            try {
                if (event instanceof MotionEvent) {
                    triggered = handleMotionEvent((MotionEvent) event);
                }
            } catch (Throwable error) {
                Log.e(TAG, "gesture event handling failed", error);
            } finally {
                try {
                    finishInputEvent(event, false);
                } catch (Throwable ignored) {
                }
            }
            if (triggered) {
                handler.post(uiService::startForegroundInFreeform);
            }
        }
    }

    /**
     * @return true when the gesture completed and the foreground app should be floated.
     */
    private boolean handleMotionEvent(MotionEvent event) {
        final int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                resetTracking();
                touchGesture = (event.getSource() & InputDevice.SOURCE_TOUCHSCREEN)
                        == InputDevice.SOURCE_TOUCHSCREEN;
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (!touchGesture) return false;
                addPointers(event);
                return false;
            case MotionEvent.ACTION_MOVE:
                updatePositions(event);
                return false;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
                updatePositions(event);
                return evaluate(event);
            case MotionEvent.ACTION_CANCEL:
                resetTracking();
                return false;
            default:
                return false;
        }
    }

    private void addPointers(MotionEvent event) {
        final int count = event.getPointerCount();
        if (count < 2) return;
        if (!tracking) {
            // Start at the first multi-finger moment and remember every pointer down position.
            tracking = true;
            trackingStart = event.getEventTime();
            maxPointers = count;
            pointers.clear();
            trackedIds = new int[count];
            trackedCount = 0;
        }
        maxPointers = Math.max(maxPointers, count);
        for (int i = 0; i < count; i++) {
            final int id = event.getPointerId(i);
            if (pointers.get(id) != null) continue;
            trackedIds = Arrays.copyOf(trackedIds, trackedCount + 1);
            trackedIds[trackedCount] = id;
            trackedCount++;
            pointers.put(id, new float[]{
                    event.getX(i), event.getY(i), event.getX(i), event.getY(i)
            });
        }
    }

    private void updatePositions(MotionEvent event) {
        if (!tracking) return;
        for (int i = 0; i < event.getPointerCount(); i++) {
            final float[] position = pointers.get(event.getPointerId(i));
            if (position == null) continue;
            position[2] = event.getX(i);
            position[3] = event.getY(i);
        }
    }

    private boolean evaluate(MotionEvent event) {
        final boolean wasTracking = tracking;
        final int count = trackedCount;
        final int seenPointers = maxPointers;
        final long duration = event.getEventTime() - trackingStart;
        final int requiredPointers = FreeformSettings.gesturePointers(context);
        final int maxDuration = FreeformSettings.gestureDurationMs(context);
        final float minDistance = FreeformSettings.gestureDistanceDp(context)
                * context.getResources().getDisplayMetrics().density;

        float sumDx = 0f;
        float sumDy = 0f;
        int samples = 0;
        for (int i = 0; i < count && i < trackedIds.length; i++) {
            final float[] position = pointers.get(trackedIds[i]);
            if (position == null) continue;
            sumDx += position[2] - position[0];
            sumDy += position[3] - position[1];
            samples++;
        }
        resetTracking();

        if (!wasTracking || samples < 2) return false;
        if (seenPointers != requiredPointers || count != requiredPointers) return false;
        if (duration < 0 || duration > maxDuration) return false;
        if (!FreeformSettings.isGestureEnabled(context)) return false;

        final float travelX = sumDx / samples;
        final float travelY = sumDy / samples;
        // Input coordinates are already in display space, so "up" on the screen is negative Y even
        // after a rotation.
        if (-travelY < minDistance) return false;
        final float maxHorizontal = Math.max(
                HORIZONTAL_SLACK_DP * context.getResources().getDisplayMetrics().density,
                -travelY * HORIZONTAL_SLACK_FRACTION);
        if (Math.abs(travelX) > maxHorizontal) return false;

        final long now = SystemClock.uptimeMillis();
        if (now - lastTriggerTime < TRIGGER_COOLDOWN_MS) return false;
        lastTriggerTime = now;
        Log.i(TAG, "three-finger swipe: distance=" + (-travelY) + " drift=" + travelX
                + " duration=" + duration);
        return true;
    }

    private void resetTracking() {
        tracking = false;
        trackedCount = 0;
        trackedIds = new int[0];
        maxPointers = 0;
        pointers.clear();
    }
}
