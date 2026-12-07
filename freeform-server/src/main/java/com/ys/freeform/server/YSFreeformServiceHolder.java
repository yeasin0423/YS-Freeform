package com.ys.freeform.server;

import static com.ys.freeform.server.util.Debug.dlog;

import android.app.ActivityThread;
import android.app.IApplicationThread;
import android.annotation.SuppressLint;
import android.app.ActivityOptions;
import android.app.ActivityOptionsHidden;
import android.app.PendingIntent;
import android.app.PendingIntentHidden;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserHandle;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import dev.rikka.tools.refine.Refine;

import com.ys.freeform.IYSFreeformDisplayCallback;
import com.ys.freeform.server.ui.AppConfig;
import com.ys.freeform.server.ui.FreeformConfig;

public class YSFreeformServiceHolder {
    private static final String TAG = "YS-Freeform/YSFreeformServiceManager";

    @SuppressLint("StaticFieldLeak")
    private static YSFreeformUIService ysFreeformUIService = null;
    private static YSFreeformService ysFreeformService = null;

    public static void init(YSFreeformUIService uiService, YSFreeformService freeformService) {
        ysFreeformUIService = uiService;
        ysFreeformService = freeformService;
    }

    public static boolean ping() {
        try {
            return ysFreeformUIService.ping();
        } catch (Exception e) {
            Log.e(TAG, e.toString());
            return false;
        }
    }

    public static void createDisplay(FreeformConfig freeformConfig, AppConfig appConfig, Surface surface, IYSFreeformDisplayCallback callback) {
        String displayName;
        displayName = appConfig.getPackageName() + "," + appConfig.getActivityName() + "," + appConfig.getUserId();
        ysFreeformService.createFreeform(
                displayName,
                callback,
                freeformConfig.getFreeformWidth(),
                freeformConfig.getFreeformHeight(),
                freeformConfig.getDensityDpi(),
                freeformConfig.getSecure(),
                freeformConfig.getOwnContentOnly(),
                freeformConfig.getShouldShowSystemDecorations(),
                surface,
                freeformConfig.getRefreshRate(),
                freeformConfig.getPresentationDeadlineNanos()
                );
    }

    public static boolean startApp(Context context, AppConfig appConfig, int displayId) {
        dlog(TAG, "startApp $appConfig displayId=$displayId");
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(appConfig.getPackageName(), appConfig.getActivityName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            intent.setAction(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            ActivityOptions activityOptions = ActivityOptions.makeBasic();
            activityOptions.setLaunchDisplayId(displayId);
            ActivityOptionsHidden activityOptionsHidden = Refine.unsafeCast(activityOptions);
            activityOptionsHidden.setCallerDisplayId(displayId);
            UserHandle userHandle = (UserHandle) UserHandle.class
                    .getMethod("of", int.class).invoke(null, appConfig.getUserId());
            Context.class.getMethod("startActivityAsUser", Intent.class, Bundle.class, UserHandle.class)
                    .invoke(context, intent, activityOptions.toBundle(), userHandle);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "startApp failed", e);
            return false;
        }
    }

    public static void startPendingIntent(PendingIntent pendingIntent, int displayId) {
        PendingIntentHidden pendingIntentHidden = Refine.unsafeCast(pendingIntent);
        ActivityOptions activityOptions = ActivityOptions.makeBasic();
        activityOptions.setLaunchDisplayId(displayId);
        ActivityOptionsHidden activityOptionsHidden = Refine.unsafeCast(activityOptions);
        activityOptionsHidden.setCallerDisplayId(displayId);

        final IApplicationThread app = ActivityThread.currentActivityThread()
                    .getApplicationThread();
        try {
            SystemServiceHolder.activityManager.sendIntentSender(
                    app,
                    pendingIntentHidden.getTarget(),
                    pendingIntentHidden.getWhitelistToken(),
                    0,
                    null,
                    null,
                    null,
                    null,
                    activityOptionsHidden.toBundle()
            );
        } catch (RemoteException e) {
            Log.e(TAG, "startPendingIntent failed!", e);
        }
    }

    public static void touch(MotionEvent event, int displayId) {
        ysFreeformService.injectInputEvent(event, displayId);
    }

    public static void back(int displayId) {
        KeyEvent down = new KeyEvent(
                SystemClock.uptimeMillis(),
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_BACK,
                0
        );
        down.setSource(InputDevice.SOURCE_KEYBOARD);
        KeyEvent up = new KeyEvent(
                SystemClock.uptimeMillis(),
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_BACK,
                0
        );
        up.setSource(InputDevice.SOURCE_KEYBOARD);
        try {
            ysFreeformService.injectInputEvent(down, displayId);
            ysFreeformService.injectInputEvent(up, displayId);
        } catch (Exception ignored) {

        }
    }

    public static void resizeFreeform(IBinder token, int width, int height, int density) {
        ysFreeformUIService.resizeFreeform(token, width, height, density);
    }

    public static void releaseFreeform(IBinder token) {
        ysFreeformUIService.releaseFreeform(token);
    }
}
