package top.niunaijun.blackbox.utils;

import android.app.Activity;
import android.os.Process;
import android.view.Display;

/**
 * Clone screens only open on displays the host may show (local change, see UPSTREAM.md).
 *
 * The screen stubs are exported and, for multi-view, may be embedded in virtual displays. Another app
 * could therefore try to open a clone's screen on a private virtual display it owns and read what it
 * shows. A clone activity created on a private display owned by anyone but the host is closed at once.
 * The main screen, public displays (casting, HDMI) and the host's own multi-view displays are allowed.
 */
public final class DisplayGuard {
    private static final String TAG = "DisplayGuard";

    private DisplayGuard() {
    }

    /** @return true if [activity] is on a private display the host does not own; logs why. */
    @SuppressWarnings("deprecation")
    public static boolean isForeignPrivateDisplay(Activity activity) {
        try {
            Display display = activity.getWindowManager().getDefaultDisplay();
            if (display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY) return false;
            if ((display.getFlags() & Display.FLAG_PRIVATE) == 0) return false;
            int owner = (int) Display.class.getMethod("getOwnerUid").invoke(display);
            if (owner == Process.myUid()) return false;
            Slog.w(TAG, "Refused " + activity.getClass().getName() + " on display " + display.getDisplayId()
                    + " owned by uid " + owner);
            return true;
        } catch (Throwable t) {
            // Can't tell who owns it; never break the host's own multi-view because of that.
            Slog.w(TAG, "Display owner check failed: " + t);
            return false;
        }
    }
}
