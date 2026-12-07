package android.view;

import android.os.IBinder;
import dev.rikka.tools.refine.RefineAs;

@RefineAs(SurfaceControl.class)
public final class SurfaceControlHidden {
    public static class Transaction {
        public void setDisplaySize(IBinder displayToken, int width, int height) {
            throw new RuntimeException("Stub!");
        }
    }
}
