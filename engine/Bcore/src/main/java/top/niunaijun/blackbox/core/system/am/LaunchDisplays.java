package top.niunaijun.blackbox.core.system.am;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Which display each clone's new tasks open on (local change, see UPSTREAM.md).
 *
 * The host can show clones inside its own private virtual displays (multi-view). A clone's activities
 * that start from inside the clone stay on the clone's display on their own, but tasks this server starts
 * (the first launch, notification taps, NEW_TASK starts) have no source activity, so Android would put
 * them on the main display. The host registers a display per clone here and the server adds it to those
 * starts. Lives in the server process.
 */
public final class LaunchDisplays {
    private static final String TAG = "LaunchDisplays";
    private static final Map<String, Integer> sDisplays = new HashMap<>();

    private LaunchDisplays() {
    }

    private static String key(int userId, String packageName) {
        return userId + ":" + packageName;
    }

    /** displayId < 0 clears the entry. */
    public static void set(String packageName, int userId, int displayId) {
        synchronized (sDisplays) {
            if (displayId < 0 || displayId == Display.DEFAULT_DISPLAY) {
                sDisplays.remove(key(userId, packageName));
            } else {
                sDisplays.put(key(userId, packageName), displayId);
            }
        }
        Slog.d(TAG, "set " + key(userId, packageName) + " -> " + displayId);
    }

    /** The registered display if it still exists, else -1 (and the stale entry is dropped). */
    public static int get(int userId, String packageName) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1;
        Integer id;
        synchronized (sDisplays) {
            id = sDisplays.get(key(userId, packageName));
        }
        if (id == null) return -1;
        DisplayManager dm = (DisplayManager) BlackBoxCore.getContext().getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null || dm.getDisplay(id) == null) {
            synchronized (sDisplays) {
                sDisplays.remove(key(userId, packageName));
            }
            return -1;
        }
        return id;
    }

    /** [options] with the launch display set, or [options] unchanged when displayId < 0. */
    public static Bundle withDisplay(Bundle options, int displayId) {
        if (displayId < 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return options;
        ActivityOptions launch = ActivityOptions.makeBasic();
        launch.setLaunchDisplayId(displayId);
        Bundle out = launch.toBundle();
        if (options != null) {
            // Keep the caller's keys (the switch animation) and add the display.
            Bundle merged = new Bundle(options);
            merged.putAll(out);
            return merged;
        }
        return out;
    }

    /** The display a task is on, or -1 if unknown. Reads the hidden TaskInfo.displayId (Android 10+). */
    public static int displayOf(ActivityManager am, int taskId) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1;
        try {
            for (ActivityManager.AppTask task : am.getAppTasks()) {
                ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                if (info.taskId != taskId && info.persistentId != taskId) continue;
                Field f = Class.forName("android.app.TaskInfo").getDeclaredField("displayId");
                f.setAccessible(true);
                return f.getInt(info);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "displayOf failed: " + t);
        }
        return -1;
    }

    /** Removes a task of ours from Android's task list. */
    public static void removeTask(ActivityManager am, int taskId) {
        try {
            for (ActivityManager.AppTask task : am.getAppTasks()) {
                ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                if (info.taskId == taskId || info.persistentId == taskId) {
                    task.finishAndRemoveTask();
                    return;
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "removeTask failed: " + t);
        }
    }
}
