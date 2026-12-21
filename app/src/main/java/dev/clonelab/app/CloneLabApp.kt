package dev.clonelab.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import dev.clonelab.app.macro.RecorderHook
import dev.clonelab.app.switcher.CloneLabForeground
import dev.clonelab.app.update.UpdateFiles
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.BActivityThread
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.app.configuration.ClientConfiguration
import top.niunaijun.blackbox.utils.DiagLog
import java.io.File

/**
 * Runs in every process (main, the engine's :black server, and each clone's stub process),
 * so it only initialises the engine. App-only state lives in [ServiceLocator], which is lazy.
 */
class CloneLabApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Must be read here, from the host's own base context, before the engine starts redirecting
        // paths and hooking Context. Inside a clone process this is the only trustworthy way to learn
        // the host files directory, which the macro recorder uses to talk to the main process.
        // UNVERIFIED on a device: that this path is readable and writable from a clone process.
        hostFilesDir = base.filesDir
        val core = BlackBoxCore.get()
        core.onBeforeMainApplicationAttach(this, base)
        core.doAttachBaseContext(base, object : ClientConfiguration() {
            override fun getHostPackageName(): String = base.packageName
            override fun isEnableDaemonService(): Boolean = true
            override fun isHideRoot(): Boolean = false
            override fun getLogSenderChatId(): String? = null
        })
        core.onAfterMainApplicationAttach(this, base)
    }

    override fun onCreate() {
        super.onCreate()
        BlackBoxCore.get().doCreate()
        installRecorderHook()
        installCloneDiagnostics()
        cleanStaleRecordings()
        cleanUpdates()
        // Main process only: clone activities live in other processes and must not count as CloneLab on screen.
        if (BlackBoxCore.get().isMainProcess) CloneLabForeground.install(this)
        if (BlackBoxCore.get().isMainProcess) watchOwnScreens()
    }

    /**
     * Main process only: a recording flag or session file left by a crash, a kill or a reboot must not
     * outlive the process that wrote it. Off the main thread; the service also cleans when it starts.
     */
    private fun cleanStaleRecordings() {
        if (!BlackBoxCore.get().isMainProcess) return
        val recorder = ServiceLocator.macroRecorder(this)
        Thread({
            try {
                recorder.cleanStale()
            } catch (e: Exception) {
                // best effort; the clones also ignore a flag that is not refreshed
            }
        }, "macro-stale-cleanup").apply { isDaemon = true }.start()
    }

    /** Main process only: downloaded updates that are installed already (or partial) are not kept. */
    private fun cleanUpdates() {
        if (!BlackBoxCore.get().isMainProcess) return
        Thread({
            try {
                UpdateFiles.cleanUp(UpdateFiles.dir(this), BuildConfig.VERSION_NAME)
                UpdateFiles.cleanUp(UpdateFiles.legacyDir(this), BuildConfig.VERSION_NAME)
            } catch (e: Exception) {
                // best effort
            }
        }, "update-cleanup").apply { isDaemon = true }.start()
    }

    /**
     * In clone processes only: hook the window of every resumed activity so the macro recorder can see
     * touches and keys. Guest activities are created by the engine, not by this Application, so the
     * engine's own callback (fired from its instrumentation delegate) is registered as well as a plain
     * one; installing twice on a window is harmless.
     */
    private fun installRecorderHook() {
        val core = BlackBoxCore.get()
        if (!core.isBlackProcess) return
        val hook = RecorderHook(hostFilesDir ?: return)
        val install = { activity: Activity ->
            val packageName = BActivityThread.getAppPackageName()
            if (packageName != null) hook.install(activity, packageName, BActivityThread.getUserId())
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = install(activity)
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        core.addAppLifecycleCallback(object : AppLifecycleCallback() {
            override fun onActivityResumed(activity: Activity) = install(activity)
        })
    }

    /** Main process: the stall watchdog runs while one of CloneLab's own screens is showing. */
    private fun watchOwnScreens() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = DiagLog.screenShown()
            override fun onActivityPaused(activity: Activity) = DiagLog.screenHidden()
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /**
     * In clone processes only: records the clone's start-up time and its screens coming and going in the
     * troubleshooting log, so a black or frozen screen can be matched to what the clone was doing.
     */
    private fun installCloneDiagnostics() {
        val core = BlackBoxCore.get()
        if (!core.isBlackProcess) return
        var appCreateStart = 0L
        @Suppress("DEPRECATION")
        fun displayOf(activity: Activity) = runCatching { activity.windowManager.defaultDisplay.displayId }.getOrNull()
        fun name(activity: Activity) = activity.javaClass.name + "@" + Integer.toHexString(System.identityHashCode(activity))
        core.addAppLifecycleCallback(object : AppLifecycleCallback() {
            override fun afterApplicationOnCreate(packageName: String, processName: String, application: Application, userId: Int) {
                DiagLog.event("Clone", "$packageName user $userId Application.onCreate took ${SystemClock.uptimeMillis() - appCreateStart} ms")
                // Troubleshooting only, off unless a developer creates files/webview-debug (adb run-as, so only
                // in a build made debuggable locally): lets chrome://inspect open a clone's web pages.
                val flag = hostFilesDir?.let { File(it, "webview-debug") }
                if (flag?.exists() == true) runCatching { android.webkit.WebView.setWebContentsDebuggingEnabled(true) }
            }
            override fun beforeApplicationOnCreate(packageName: String, processName: String, application: Application, userId: Int) {
                appCreateStart = SystemClock.uptimeMillis()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
                DiagLog.event("Screen", "created ${name(activity)} display ${displayOf(activity)}")
            override fun onActivityResumed(activity: Activity) {
                DiagLog.screenShown()
                DiagLog.event("Screen", "resumed ${name(activity)}")
            }
            override fun onActivityPaused(activity: Activity) {
                DiagLog.screenHidden()
                DiagLog.event("Screen", "paused ${name(activity)}")
            }
            override fun onActivityDestroyed(activity: Activity) = DiagLog.event("Screen", "destroyed ${name(activity)}")
        })
    }

    companion object {
        /** The host app's files directory, captured in [attachBaseContext]; see there. */
        @Volatile
        var hostFilesDir: File? = null
            private set
    }
}
