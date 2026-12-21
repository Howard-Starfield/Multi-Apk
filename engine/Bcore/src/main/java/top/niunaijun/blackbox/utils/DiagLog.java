package top.niunaijun.blackbox.utils;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Persistent troubleshooting log (local change, see UPSTREAM.md).
 *
 * Every process (CloneLab, the :black server, each clone's :pN) appends to its own file in the host's
 * files/logs folder, so the record survives the logcat buffer rolling over and the process dying. It holds
 * engine warnings and errors (via {@link Slog}), explicit events, uncaught crashes, and main-thread stalls
 * (the "black screen that hangs" case). Files are capped and rolled once; CloneLab exports them.
 *
 * Writing is done on one background thread; only a crash flushes synchronously.
 */
public final class DiagLog {
    private static final String TAG = "DiagLog";
    public static final String DIR = "logs";
    private static final long MAX_BYTES = 512 * 1024;
    /** A main thread busy this long is logged as a stall, with its stack. */
    private static final long STALL_MS = 4000;
    private static final long PING_MS = 1000;

    private static volatile File sFile;
    private static volatile String sProcess = "?";
    private static final LinkedBlockingQueue<String> sQueue = new LinkedBlockingQueue<>(2000);
    private static final Object sWriteLock = new Object();
    private static OutputStream sOut;
    private static boolean sCrashHandlerInstalled;
    /** The stall watchdog runs during start-up and while a screen of this process is showing (battery). */
    private static final long STARTUP_WATCH_MS = 30_000;
    private static final Object sWake = new Object();
    private static int sScreens;
    private static long sWatchUntil;

    private DiagLog() {
    }

    /** Call once per process, as early as possible, with the host's real files directory. */
    public static synchronized void init(File hostFilesDir, String processName, String role) {
        if (sFile != null || hostFilesDir == null) return;
        try {
            File dir = new File(hostFilesDir, DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            sProcess = processName == null ? "?" : processName;
            String safe = sProcess.replace(':', '_').replace('/', '_');
            sFile = new File(dir, safe + ".log");
            Thread writer = new Thread(DiagLog::drain, "diaglog-writer");
            writer.setDaemon(true);
            writer.start();
            event("Process", "started " + role + " pid=" + Process.myPid());
        } catch (Throwable t) {
            Log.w(TAG, "init failed: " + t);
        }
    }

    /** A screen of this process came to the front; the stall watchdog runs while any is shown. */
    public static void screenShown() {
        synchronized (sWake) {
            sScreens++;
            sWake.notifyAll();
        }
    }

    public static void screenHidden() {
        synchronized (sWake) {
            if (sScreens > 0) sScreens--;
        }
    }

    /** Blocks the watchdog, without waking up, while nothing in this process is worth watching. */
    private static void awaitWatching() throws InterruptedException {
        synchronized (sWake) {
            while (sScreens == 0 && SystemClock.uptimeMillis() >= sWatchUntil) {
                sWake.wait();
            }
        }
    }

    public static void event(String tag, String msg) {
        // Also to logcat: release builds are not debuggable, so the files can't be read over adb.
        Log.i(TAG, tag + ": " + msg);
        log('I', tag, msg, null);
    }

    public static void log(char level, String tag, String msg, Throwable tr) {
        if (sFile == null) return;
        String line = format(level, tag, msg, tr);
        // Never block the caller: when the writer falls behind, the oldest lines go.
        if (!sQueue.offer(line)) {
            sQueue.poll();
            sQueue.offer(line);
        }
    }

    private static String format(char level, String tag, String msg, Throwable tr) {
        StringBuilder b = new StringBuilder(128);
        b.append(new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date()))
                .append(' ').append(Process.myPid()).append(' ').append(Process.myTid())
                .append(' ').append(level).append(' ').append(tag).append(": ").append(msg);
        if (tr != null) b.append('\n').append(Log.getStackTraceString(tr));
        return b.append('\n').toString();
    }

    private static void drain() {
        while (true) {
            try {
                String line = sQueue.take();
                synchronized (sWriteLock) {
                    write(line);
                    String more;
                    while ((more = sQueue.poll()) != null) write(more);
                    if (sOut != null) sOut.flush();
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                Log.w(TAG, "write failed: " + t);
                closeQuietly();
            }
        }
    }

    /** Caller holds sWriteLock. */
    private static void write(String line) throws java.io.IOException {
        File file = sFile;
        if (file == null) return;
        if (sOut == null || file.length() > MAX_BYTES) {
            closeQuietly();
            if (file.length() > MAX_BYTES) {
                File old = new File(file.getPath() + ".1");
                //noinspection ResultOfMethodCallIgnored
                old.delete();
                //noinspection ResultOfMethodCallIgnored
                file.renameTo(old);
            }
            sOut = new FileOutputStream(file, true);
        }
        sOut.write(line.getBytes(StandardCharsets.UTF_8));
    }

    private static void closeQuietly() {
        try {
            if (sOut != null) sOut.close();
        } catch (Throwable ignored) {
        }
        sOut = null;
    }

    /**
     * Records uncaught exceptions before the previous handler (the engine's or the app's) runs. Call late in
     * start-up so it wraps whatever handlers were set before it; it is installed once per process.
     */
    public static synchronized void installCrashHandler() {
        if (sCrashHandlerInstalled || sFile == null) return;
        sCrashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                String line = format('F', "Crash", "uncaught on thread " + t.getName(), e);
                synchronized (sWriteLock) {
                    String pending;
                    while ((pending = sQueue.poll()) != null) write(pending);
                    write(line);
                    if (sOut != null) sOut.flush();
                }
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(t, e);
        });
    }

    /**
     * Logs when the main thread stops handling messages for {@link #STALL_MS} or more (a frozen or black
     * screen), with the main thread's stack at that moment, and how long the stall lasted once it ends.
     */
    public static synchronized void startMainThreadWatchdog() {
        if (sFile == null) return;
        sWatchUntil = SystemClock.uptimeMillis() + STARTUP_WATCH_MS;
        final Handler main = new Handler(Looper.getMainLooper());
        final Thread mainThread = Looper.getMainLooper().getThread();
        Thread watchdog = new Thread(() -> {
            final long[] handledAt = {SystemClock.uptimeMillis()};
            while (true) {
                try {
                    awaitWatching();
                } catch (InterruptedException e) {
                    return;
                }
                final long sentAt = SystemClock.uptimeMillis();
                main.post(() -> handledAt[0] = SystemClock.uptimeMillis());
                try {
                    Thread.sleep(PING_MS);
                } catch (InterruptedException e) {
                    return;
                }
                if (handledAt[0] >= sentAt) continue;
                long stalledSince = sentAt;
                boolean reported = false;
                while (handledAt[0] < sentAt) {
                    long blocked = SystemClock.uptimeMillis() - stalledSince;
                    if (!reported && blocked >= STALL_MS) {
                        reported = true;
                        StringBuilder stack = new StringBuilder();
                        for (StackTraceElement el : mainThread.getStackTrace()) {
                            stack.append("\n    at ").append(el);
                        }
                        log('W', "Stall", "main thread blocked " + blocked + " ms" + stack, null);
                    }
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (reported) {
                    log('W', "Stall", "main thread resumed after " + (handledAt[0] - stalledSince) + " ms", null);
                }
            }
        }, "diaglog-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }
}
