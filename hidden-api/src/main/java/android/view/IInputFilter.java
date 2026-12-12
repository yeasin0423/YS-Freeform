package android.view;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

/**
 * Compile-time stub for the framework's hidden {@code IInputFilter} AIDL interface. The real
 * interface is provided by the boot classpath inside system_server; only the class shape has to
 * match so {@link android.view.WindowManagerInternal#setInputFilter} accepts our implementation.
 */
public interface IInputFilter extends IInterface {
    void install(IInputFilterHost host) throws RemoteException;

    void uninstall() throws RemoteException;

    void filterInputEvent(InputEvent event, int policyFlags) throws RemoteException;

    abstract class Stub extends Binder implements IInputFilter {
        public static IInputFilter asInterface(IBinder binder) {
            throw new RuntimeException("Stub!");
        }

        public IBinder asBinder() {
            return this;
        }
    }
}
