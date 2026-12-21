package top.niunaijun.blackbox.utils;

import android.view.Display;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Multi-view (local change, see UPSTREAM.md): input the host forwards to this clone process for the clone's
 * windows on one display. Android 14+ refuses input injection by apps, so the host cannot inject into a tile;
 * the clone process hands the event to its own window instead, through the window's normal input pipeline
 * (ViewRootImpl.dispatchInputEvent), so focus, IME and gestures behave as for real input.
 *
 * Coordinates arrive in display pixels. A touch goes to the top window under the finger when it goes down and
 * stays with that window until the gesture ends. A key goes to the focused window. Main thread only.
 */
public final class DisplayInput {
    private static final String TAG = "DisplayInput";

    private static Object sGestureRoot;
    private static int sGestureDisplay = Display.INVALID_DISPLAY;

    private DisplayInput() {
    }

    public static void dispatch(int displayId, InputEvent event) {
        try {
            if (event instanceof MotionEvent) {
                touch(displayId, (MotionEvent) event);
            } else if (event instanceof KeyEvent) {
                key(displayId, (KeyEvent) event);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "dispatch failed: " + t);
        }
    }

    private static void touch(int displayId, MotionEvent event) throws Exception {
        int action = event.getActionMasked();
        Object root;
        if (action == MotionEvent.ACTION_DOWN || sGestureRoot == null || sGestureDisplay != displayId) {
            root = rootAt(displayId, event.getX(), event.getY());
            sGestureRoot = root;
            sGestureDisplay = displayId;
        } else {
            root = sGestureRoot;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            sGestureRoot = null;
        }
        if (root == null) return;
        View view = viewOf(root);
        if (view == null) return;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        MotionEvent local = MotionEvent.obtain(event);
        local.offsetLocation(-loc[0], -loc[1]);
        deliver(root, view, local);
    }

    private static void key(int displayId, KeyEvent event) throws Exception {
        Object target = null;
        List<Object> roots = roots(displayId);
        for (int i = roots.size() - 1; i >= 0; i--) {
            View view = viewOf(roots.get(i));
            if (view != null && view.hasWindowFocus()) {
                target = roots.get(i);
                break;
            }
        }
        if (target == null && !roots.isEmpty()) target = roots.get(roots.size() - 1);
        if (target == null) return;
        deliver(target, viewOf(target), event);
    }

    /** The top visible window on the display containing the point, else the top visible window. */
    private static Object rootAt(int displayId, float x, float y) throws Exception {
        List<Object> roots = roots(displayId);
        int[] loc = new int[2];
        for (int i = roots.size() - 1; i >= 0; i--) {
            View view = viewOf(roots.get(i));
            if (view == null) continue;
            view.getLocationOnScreen(loc);
            if (x >= loc[0] && y >= loc[1] && x < loc[0] + view.getWidth() && y < loc[1] + view.getHeight()) {
                return roots.get(i);
            }
        }
        return roots.isEmpty() ? null : roots.get(roots.size() - 1);
    }

    /** This process's visible windows on the display, bottom to top (the order they were added). */
    private static List<Object> roots(int displayId) throws Exception {
        Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
        Object global = wmg.getMethod("getInstance").invoke(null);
        Field f = wmg.getDeclaredField("mRoots");
        f.setAccessible(true);
        Object lock = null;
        try {
            Field lockField = wmg.getDeclaredField("mLock");
            lockField.setAccessible(true);
            lock = lockField.get(global);
        } catch (NoSuchFieldException ignored) {
        }
        List<?> all;
        if (lock != null) {
            synchronized (lock) {
                all = new ArrayList<>((List<?>) f.get(global));
            }
        } else {
            all = new ArrayList<>((List<?>) f.get(global));
        }
        List<Object> out = new ArrayList<>();
        for (Object root : all) {
            View view = viewOf(root);
            if (view == null || !view.isShown() || view.getDisplay() == null) continue;
            if (view.getDisplay().getDisplayId() != displayId) continue;
            out.add(root);
        }
        return out;
    }

    private static View viewOf(Object root) {
        try {
            return (View) root.getClass().getMethod("getView").invoke(root);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method sDispatchInputEvent;

    /** Through the window's input stages (IME, back, pointer handling); falls back to the view tree. */
    private static void deliver(Object root, View view, InputEvent event) {
        try {
            if (sDispatchInputEvent == null) {
                sDispatchInputEvent = root.getClass().getMethod("dispatchInputEvent", InputEvent.class);
            }
            sDispatchInputEvent.invoke(root, event);
            return;
        } catch (Throwable t) {
            Slog.w(TAG, "dispatchInputEvent unavailable, using the view tree: " + t);
        }
        if (view == null) return;
        if (event instanceof MotionEvent) {
            view.dispatchTouchEvent((MotionEvent) event);
        } else if (event instanceof KeyEvent) {
            view.dispatchKeyEvent((KeyEvent) event);
        }
    }
}
