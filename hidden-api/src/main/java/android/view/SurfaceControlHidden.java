package android.view;

import android.os.IBinder;
import dev.rikka.tools.refine.RefineAs;

@RefineAs(SurfaceControl.class)
public final class SurfaceControlHidden {
    public static class Transaction {
        // SurfaceControl.Transaction methods return the transaction for chaining on Android 16.
        // Declaring this void would link as setDisplaySize(...)V and throw NoSuchMethodError.
        public Transaction setDisplaySize(IBinder displayToken, int width, int height) {
            throw new RuntimeException("Stub!");
        }
    }
}
