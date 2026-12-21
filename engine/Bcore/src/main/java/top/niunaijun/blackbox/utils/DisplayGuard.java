package top.niunaijun.blackbox.utils;

import android.app.Activity;
import android.view.Display;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;

/**
 * Clone screens only open where the host shows them (local change, see UPSTREAM.md).
 *
 * The screen stubs are exported and, for multi-view, may be embedded in virtual displays. Another app,
 * or a clone's own app code (it runs under the host's uid, so owning a display proves nothing), could
 * try to open a clone's screen on a private virtual display it controls and read what it shows. A clone
 * activity on a private display is allowed only if that display is the one the host registered for this
 * clone (multi-view); otherwise it is closed at once. The main screen and public displays (casting, HDMI)
 * are unaffected.
 */
public final class DisplayGuard {
    private static final String TAG = "DisplayGuard";

    private DisplayGuard() {
    }

    /** @return true if [activity], in a clone process, is on a private display not registered for this clone. */
    @SuppressWarnings("deprecation")
    public static boolean isForeignPrivateDisplay(Activity activity) {
        if (!BlackBoxCore.get().isBlackProcess()) return false; // host screens (e.g. the tile anchor) are the host's
        Display display = activity.getWindowManager().getDefaultDisplay();
        if (display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY) return false;
        if ((display.getFlags() & Display.FLAG_PRIVATE) == 0) return false;
        int registered = BlackBoxCore.getBActivityManager().getLaunchDisplay(
                BActivityThread.getAppPackageName(), BActivityThread.getUserId());
        if (registered == display.getDisplayId()) return false;
        // Includes the case where the server could not be asked: refusing is the safe answer.
        Slog.w(TAG, "Refused " + activity.getClass().getName() + " on private display " + display.getDisplayId()
                + " (registered for this clone: " + registered + ")");
        return true;
    }
}
