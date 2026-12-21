package dev.clonelab.app.multiview

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import dev.clonelab.app.R
import dev.clonelab.app.ServiceLocator
import dev.clonelab.app.model.CloneId
import dev.clonelab.app.model.CloneRecord
import dev.clonelab.app.ui.AppVisuals
import rikka.shizuku.Shizuku

/** The dialog that picks the clones for multi-view. */
object MultiViewPicker {

    /** Whether [count] picked clones can be opened. Pure. */
    fun canOpen(count: Int): Boolean = count in MultiViewGeometry.MIN_TILES..MultiViewGeometry.MAX_TILES

    private const val GB = 1024L * 1024 * 1024

    /**
     * Whether [count] clones at once are likely to run the phone out of memory. Each running app can take
     * 250-500 MB; below about 6 GB of RAM, more than two at once makes Android kill and stall. Pure.
     */
    fun memoryTight(totalBytes: Long, count: Int): Boolean = count > 2 && totalBytes in 1 until 6 * GB

    private fun totalMemBytes(activity: Activity): Long {
        val info = android.app.ActivityManager.MemoryInfo()
        activity.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(info)
        return info.totalMem
    }

    /** The clones checked when the dialog opens: the running multi-view's, if any. Pure. */
    fun initialChecks(records: List<CloneRecord>, current: List<CloneId>): BooleanArray =
        BooleanArray(records.size) { records[it].id in current }

    /** On Android 12+ multi-view needs Shizuku; asks for it (or explains how to get it) before opening. */
    private fun openWhenAllowed(activity: Activity, picked: List<CloneId>) {
        if (!ShizukuShell.needed) {
            MultiViewActivity.start(activity, picked)
            return
        }
        when (ShizukuShell.state()) {
            ShizukuShell.State.READY -> MultiViewActivity.start(activity, picked)
            ShizukuShell.State.NO_PERMISSION -> {
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != ShizukuShell.PERMISSION_REQUEST) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (grantResult == PackageManager.PERMISSION_GRANTED && !activity.isFinishing) {
                            MultiViewActivity.start(activity, picked)
                        }
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                ShizukuShell.requestPermission()
            }
            ShizukuShell.State.DENIED -> explain(activity, R.string.multiview_shizuku_denied)
            ShizukuShell.State.NOT_RUNNING -> explain(activity, R.string.multiview_shizuku_needed)
        }
    }

    private fun explain(activity: Activity, message: Int) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.multiview_title)
            .setMessage(message)
            .setPositiveButton(R.string.multiview_shizuku_get) { _, _ ->
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_URL)))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private const val SHIZUKU_URL = "https://shizuku.rikka.app/download/"

    fun show(activity: Activity) {
        if (!MultiViewActivity.supported) {
            Toast.makeText(activity, R.string.multiview_unsupported, Toast.LENGTH_LONG).show()
            return
        }
        val records = ServiceLocator.store(activity).all().sortedBy { it.sortOrder }
        if (records.size < MultiViewGeometry.MIN_TILES) {
            Toast.makeText(activity, R.string.multiview_none, Toast.LENGTH_LONG).show()
            return
        }
        val checked = initialChecks(records, MultiViewSession.tiles.value.map { it.id })
        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.multiview_pick_title)
            .setMultiChoiceItems(records.map { AppVisuals.label(it) }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(R.string.multiview_pick_start, null)
            .setNegativeButton(R.string.cancel, null)
        if (MultiViewSession.isActive) {
            builder.setNeutralButton(R.string.multiview_show_grid) { _, _ -> MultiViewActivity.showGrid(activity) }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val picked = records.filterIndexed { i, _ -> checked[i] }.map { it.id }
                if (!canOpen(picked.size)) {
                    Toast.makeText(activity, R.string.multiview_pick_count, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (memoryTight(totalMemBytes(activity), picked.size)) {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.multiview_title)
                        .setMessage(activity.getString(R.string.multiview_low_memory, totalMemBytes(activity) / GB))
                        .setPositiveButton(R.string.multiview_pick_start) { _, _ -> openWhenAllowed(activity, picked) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                } else {
                    openWhenAllowed(activity, picked)
                }
            }
        }
        dialog.show()
    }
}
