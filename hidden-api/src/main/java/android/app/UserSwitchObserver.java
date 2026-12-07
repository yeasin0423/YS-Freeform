package android.app;

import android.os.Binder;

public abstract class UserSwitchObserver extends Binder {
    public void onUserSwitchComplete(int newUserId) {}
}
