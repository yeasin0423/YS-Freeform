package com.android.server.display;

import android.view.Display;
import android.view.DisplayShape;

final class DisplayDeviceInfo {
    public static final int FLAG_SECURE = 1 << 2;
    public static final int FLAG_OWN_CONTENT_ONLY = 1 << 7;
    public static final int FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS = 1 << 12;
    public static final int FLAG_TRUSTED = 1 << 13;
    public static final int TOUCH_VIRTUAL = 3;

    public String name;
    public String uniqueId;
    public int width;
    public int height;
    public int modeId;
    public int defaultModeId;
    public Display.Mode[] supportedModes = new Display.Mode[0];
    public int densityDpi;
    public float xDpi;
    public float yDpi;
    public long presentationDeadlineNanos;
    public int flags;
    public DisplayShape displayShape;
    public int touch;
    public int type;
}
