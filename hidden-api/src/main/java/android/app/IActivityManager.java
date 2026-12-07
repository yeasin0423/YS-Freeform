package android.app;

import android.content.IIntentSender;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;

public interface IActivityManager extends IInterface {
    void registerUserSwitchObserver(IUserSwitchObserver observer, String name);
    void unregisterUserSwitchObserver(IUserSwitchObserver observer);
    int sendIntentSender(IApplicationThread caller, IIntentSender target, IBinder whitelistToken,
            int code, android.content.Intent intent, String resolvedType,
            android.content.IIntentReceiver finishedReceiver, String requiredPermission,
            Bundle options) throws android.os.RemoteException;

    abstract class Stub extends Binder implements IActivityManager {
        public static IActivityManager asInterface(IBinder binder) { throw new RuntimeException("Stub!"); }
    }
}
