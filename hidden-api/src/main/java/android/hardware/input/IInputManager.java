package android.hardware.input;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.view.InputEvent;
import android.view.InputMonitor;

public interface IInputManager extends IInterface {
    boolean injectInputEvent(InputEvent event, int mode);
    /** Creates a gesture monitor for the given display. Requires MONITOR_INPUT (held by system). */
    InputMonitor monitorGestureInput(IBinder token, String name, int displayId);
    abstract class Stub extends Binder implements IInputManager {
        public static IInputManager asInterface(IBinder binder) { throw new RuntimeException("Stub!"); }
    }
}
