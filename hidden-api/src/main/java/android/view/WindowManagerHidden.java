package android.view;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(WindowManager.class)
public interface WindowManagerHidden {
    class LayoutParams extends ViewGroup.LayoutParams {
        public static final int TYPE_APPLICATION_OVERLAY = 2038;
        public static final int FLAG_NOT_FOCUSABLE = 0x00000008;
        public static final int FLAG_NOT_TOUCHABLE = 0x00000010;
        public static final int FLAG_NOT_TOUCH_MODAL = 0x00000020;
        public static final int FLAG_WATCH_OUTSIDE_TOUCH = 0x00040000;
        public static final int FLAG_HARDWARE_ACCELERATED = 0x01000000;
        public static final int FLAG_LAYOUT_IN_SCREEN = 0x00000100;
        public static final int FLAG_LAYOUT_NO_LIMITS = 0x00000200;
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS = 3;
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES = 1;
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER = 2;
        public static final int WRAP_CONTENT = -2;

        public static final int SYSTEM_FLAG_SHOW_FOR_ALL_USERS = 0x00000010;
        public static final int PRIVATE_FLAG_TRUSTED_OVERLAY = 0x20000000;
        public static final int PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY = 1 << 3;
        public static final int PRIVATE_FLAG_NO_MOVE_ANIMATION = 1 << 6;

        public int x;
        public int y;
        public int gravity;
        public int type;
        public int width;
        public int height;
        public int flags;
        public int format;
        public int privateFlags;
        public int layoutInDisplayCutoutMode;
        public int windowAnimations;

        public LayoutParams() {
            super(MATCH_PARENT, MATCH_PARENT);
            throw new RuntimeException("Stub!");
        }
    }
}
