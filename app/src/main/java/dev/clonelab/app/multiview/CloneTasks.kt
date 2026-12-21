package dev.clonelab.app.multiview

import android.app.ActivityManager

/** Which multi-view displays show a clone screen, read from CloneLab's own task list. */
object CloneTasks {
    /** Clone screens are the engine's stub activities; the anchor and CloneLab's own screens are not. */
    private const val STUB_PREFIX = "top.niunaijun.blackbox.proxy."

    /** Whether a task whose top activity is [className] shows a clone. Pure. */
    fun isClone(className: String?): Boolean = className != null && className.startsWith(STUB_PREFIX)

    /** Display ids with at least one clone task, or null if Android's task list could not be read. */
    fun displaysWithClone(am: ActivityManager): Set<Int>? = try {
        val field = Class.forName("android.app.TaskInfo").getDeclaredField("displayId").apply { isAccessible = true }
        am.appTasks.mapNotNull { task ->
            val info = task.taskInfo
            val top = info.topActivity?.className ?: info.baseActivity?.className
            if (isClone(top)) field.getInt(info) else null
        }.toSet()
    } catch (t: Throwable) {
        null
    }
}
