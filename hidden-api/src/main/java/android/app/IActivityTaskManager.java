package android.app;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;

public interface IActivityTaskManager extends IInterface {
    void registerTaskStackListener(ITaskStackListener listener);
    void unregisterTaskStackListener(ITaskStackListener listener);
    boolean removeTask(int taskId);
    void moveRootTaskToDisplay(int taskId, int displayId);
    java.util.List<android.app.ActivityManager.RunningTaskInfo> getTasks(
            int maxNum, boolean filterOnlyVisibleRecents, boolean keepIntentExtra, int displayId);
    android.window.TaskSnapshot getTaskSnapshot(int taskId, boolean isLowResolution);
    android.window.TaskSnapshot takeTaskSnapshot(int taskId, boolean updateCache);

    abstract class Stub extends Binder implements IActivityTaskManager {
        public static IActivityTaskManager asInterface(IBinder binder) { throw new RuntimeException("Stub!"); }
    }
}
