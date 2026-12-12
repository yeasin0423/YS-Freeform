package android.view;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

/**
 * Compile-time stub for the framework's hidden {@code IInputFilterHost} AIDL interface. The host
 * is created by InputManagerService and injects the events our filter lets through.
 */
public interface IInputFilterHost extends IInterface {
    void sendInputEvent(InputEvent event, int policyFlags) throws RemoteException;

    abstract class Stub extends Binder implements IInputFilterHost {
        public static IInputFilterHost asInterface(IBinder binder) {
            throw new RuntimeException("Stub!");
        }

        public IBinder asBinder() {
            return this;
        }
    }
}
