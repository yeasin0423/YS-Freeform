package android.app;

import android.os.IRemoteCallback;

public abstract class UserSwitchObserver extends IUserSwitchObserver.Stub {
    public void onBeforeUserSwitching(int newUserId, IRemoteCallback reply) {}
    public void onUserSwitching(int newUserId, IRemoteCallback reply) {}
    public void onUserSwitchComplete(int newUserId) {}
    public void onForegroundProfileSwitch(int newProfileId) {}
    public void onLockedBootComplete(int newUserId) {}
}
