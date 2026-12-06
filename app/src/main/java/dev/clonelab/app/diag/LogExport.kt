package dev.clonelab.app.diag

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import dev.clonelab.app.BuildConfig
import top.niunaijun.blackbox.utils.DiagLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packs everything needed to troubleshoot a crash, a hang or a black screen into one zip the user can
 * share: the persistent per-process logs (see [DiagLog]), the current logcat of CloneLab's uid (which
 * includes every clone, since they run under it), why recent processes ended, and the phone's basics.
 */
object LogExport {

    private const val EXPORT_DIR = "logs-export"

    /** Builds the zip. Blocking (runs logcat); call off the main thread. */
    fun build(context: Context): File {
        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val zip = File(dir, "clonelab-logs-$stamp.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            fun put(name: String, text: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
            put("device.txt", deviceInfo(context))
            put("exit-reasons.txt", exitReasons(context))
            put("logcat.txt", logcat())
            File(context.filesDir, DiagLog.DIR).listFiles()?.sortedBy { it.name }?.forEach { file ->
                out.putNextEntry(ZipEntry("logs/${file.name}"))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        return zip
    }

    fun shareIntent(context: Context, zip: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.logs", zip)
        return Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, zip.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun deviceInfo(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return buildString {
            appendLine("CloneLab ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${context.packageName}")
            appendLine("Device ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) build ${Build.DISPLAY}")
            appendLine("RAM total ${mem.totalMem / MB} MB, available ${mem.availMem / MB} MB, low=${mem.lowMemory}")
            appendLine("Exported ${Date()}")
            appendLine()
            appendLine("Running processes:")
            am.runningAppProcesses?.forEach { appendLine("  ${it.pid} ${it.processName} importance=${it.importance}") }
        }
    }

    /** Android 11+: whether each recent CloneLab or clone process crashed, froze, or was killed for memory. */
    private fun exitReasons(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "Needs Android 11 or later.\n"
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val reasons = runCatching { am.getHistoricalProcessExitReasons(null, 0, 100) }.getOrElse {
            return "Unavailable: $it\n"
        }
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        return buildString {
            for (r in reasons) {
                append(time.format(Date(r.timestamp))).append("  ").append(r.processName)
                append("  pid=").append(r.pid).append("  reason=").append(reasonName(r.reason))
                append("  status=").append(r.status).append("  importance=").append(r.importance)
                append("  pss=").append(r.pss / 1024).append("MB")
                r.description?.let { append("  \"").append(it).append('"') }
                appendLine()
            }
            if (reasons.isEmpty()) appendLine("None recorded.")
        }
    }

    private fun reasonName(reason: Int) = when (reason) {
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "UNKNOWN($reason)"
    }

    /** An app may read the log lines of its own uid, which covers CloneLab and all of its clones. */
    private fun logcat(): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "20000")
            .redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        process.waitFor(10, TimeUnit.SECONDS)
        text
    }.getOrElse { "logcat failed: $it\n" }

    private const val MB = 1024 * 1024
}
