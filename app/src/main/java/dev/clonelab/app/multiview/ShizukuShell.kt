package dev.clonelab.app.multiview

import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import rikka.shizuku.Shizuku

/** Runs shell commands through Shizuku (the app that holds ADB's shell identity). */
object ShizukuShell {
    private const val TAG = "ShizukuShell"
    const val PERMISSION_REQUEST = 7301

    enum class State { READY, NOT_RUNNING, NO_PERMISSION, DENIED }

    /** Android 12+ refuses a first activity on an app's own private display without a shell-level start. */
    val needed: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun state(): State {
        val running = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
        if (!running) return State.NOT_RUNNING
        return when {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> State.READY
            Shizuku.shouldShowRequestPermissionRationale() -> State.DENIED
            else -> State.NO_PERMISSION
        }
    }

    fun requestPermission() = Shizuku.requestPermission(PERMISSION_REQUEST)

    /**
     * Runs [cmd] as the shell and returns its exit code, or null if it could not run. Blocks: call off the main
     * thread. Shizuku's newProcess is private in API 13 (still served by the Shizuku app); reached by reflection.
     */
    fun run(vararg cmd: String, timeoutMs: Long = 5_000): Int? = try {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        )
        method.isAccessible = true
        val process = method.invoke(null, arrayOf(*cmd), null, null) as Process
        // ShizukuRemoteProcess has no timed wait (exitValue throws until the plain waitFor returns); the
        // commands used here end within moments, so a watchdog only guards against a stuck Shizuku.
        val watchdog = Thread {
            try {
                Thread.sleep(timeoutMs)
                process.destroy()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }
        val code = process.waitFor()
        watchdog.interrupt()
        val err = runCatching { process.errorStream.bufferedReader().readText() }.getOrDefault("")
        if (err.isNotBlank()) Log.w(TAG, "${cmd.joinToString(" ")}: $err")
        code
    } catch (t: Throwable) {
        Log.w(TAG, "run failed: $t")
        null
    }

    /** Puts [DisplayAnchorActivity] on [displayId] as the shell. */
    fun startAnchor(packageName: String, displayId: Int): Boolean =
        run(
            "am", "start", "--display", displayId.toString(), "-f", "0x18000000",
            "-n", "$packageName/${DisplayAnchorActivity::class.java.name}",
        ) == 0
}
