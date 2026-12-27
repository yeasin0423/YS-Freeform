package com.ys.freeform.server;

/**
 * Extra edge-swipe band beside the sidebar handle.
 *
 * <p>The sidebar's overlay window only covers the visible handle and a narrow grab margin. That
 * keeps ordinary touches near the screen edge (for example package-installer buttons) passing
 * through to the app underneath. A swipe that starts inside the wider system back-gesture band
 * beside the handle is intercepted earlier in the input pipeline by {@link FreeformInputFilter},
 * so it opens the sidebar instead of navigating back without needing a wide touchable overlay.
 *
 * <p>The sidebar publishes the rectangle of this additional band through the system-server
 * service. Disabled states use {@link #SIDE_NONE}.
 */
final class SidebarEdgeGesture {
    static final int SIDE_NONE = 0;
    static final int SIDE_LEFT = -1;
    static final int SIDE_RIGHT = 1;

    private static final class State {
        final int side;
        final int left;
        final int top;
        final int right;
        final int bottom;

        State(int side, int left, int top, int right, int bottom) {
            this.side = side;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        boolean contains(float x, float y) {
            return side != SIDE_NONE
                    && x >= left && x < right
                    && y >= top && y < bottom;
        }
    }

    private static final State DISABLED = new State(SIDE_NONE, 0, 0, 0, 0);
    private static volatile State state = DISABLED;
    private static volatile boolean suspended;

    private SidebarEdgeGesture() {}

    static void update(int side, int left, int top, int right, int bottom) {
        if ((side != SIDE_LEFT && side != SIDE_RIGHT) || right <= left || bottom <= top) {
            state = DISABLED;
            return;
        }
        state = new State(side, left, top, right, bottom);
    }

    /** Suspends interception without discarding the published rectangle. */
    static void setSuspended(boolean value) {
        suspended = value;
    }

    /** Returns the side of the band containing the point, or {@link #SIDE_NONE}. */
    static int sideAt(float x, float y) {
        if (suspended) return SIDE_NONE;
        State current = state;
        return current.contains(x, y) ? current.side : SIDE_NONE;
    }

    /** Whether a horizontal movement opens the sidebar from the given side. */
    static boolean isInward(int side, float dx) {
        return side == SIDE_LEFT ? dx > 0f : side == SIDE_RIGHT && dx < 0f;
    }
}
