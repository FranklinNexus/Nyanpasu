package com.kuroshimira.nyanpasu.ui

import android.text.format.DateFormat
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.schedule.LastAutoUpdate
import com.kuroshimira.nyanpasu.schedule.ScheduleResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 自动换壁纸开关、调度间隔 UI；从 [MainActivity] 拆出。
 */
class ScheduleUiController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun homeState(): Int
        fun lockState(): Int
        fun onColdStartRefillPrefetch()
        fun onPrefsChangedInvalidatePrefetch()
        fun onRequestAutoUpdatePermissions()
    }

    fun refreshOnColdStart() {
        ensureScheduleIfEnabled()
        callbacks.onColdStartRefillPrefetch()
    }

    fun refreshAfterPrefsChanged() {
        if (binding.switchDaily.isChecked && callbacks.homeState() == 0 && callbacks.lockState() == 0) {
            rescheduleIfEnabled()
        }
        callbacks.onPrefsChangedInvalidatePrefetch()
    }

    fun updateInfoText(index: Int) {
        binding.tvScheduleInfo.text =
            activity.getString(
                if (binding.switchDaily.isChecked) R.string.schedule_auto_label else R.string.schedule_off_label,
                WallpaperPrefs.scheduleLabel(activity, index),
            )
    }

    fun showScheduleDialog() {
        val labels =
            Array(WallpaperPrefs.SCHEDULE_COUNT) { WallpaperPrefs.scheduleLabel(activity, it) }
        val receipt = LastAutoUpdate.read(WallpaperPrefs.prefs(activity))
        val title = activity.getString(R.string.schedule_dialog_title)
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (receipt == null) title else {
                val (time, result) = receipt
                val skeleton = if (DateFormat.is24HourFormat(activity)) "yMMMdHm" else "yMMMdhm"
                val pattern = DateFormat.getBestDateTimePattern(Locale.ENGLISH, skeleton)
                val formatted = SimpleDateFormat(pattern, Locale.ENGLISH).format(Date(time))
                activity.getString(R.string.schedule_with_receipt, title, formatted, activity.getString(result.label))
            })
            .setItems(labels) { _, which ->
                val index = WallpaperPrefs.coerceScheduleIndex(which)
                WallpaperPrefs.prefs(activity).edit()
                    .putInt(WallpaperPrefs.KEY_SCHEDULE_INDEX, index)
                    .apply()
                updateInfoText(index)
                if (binding.switchDaily.isChecked) {
                    callbacks.onRequestAutoUpdatePermissions()
                    reportResult(AutoWallpaperScheduler.schedule(activity))
                }
            }
            .show()
    }

    fun reportResult(result: ScheduleResult) {
        if (result == ScheduleResult.DAILY_FALLBACK_CHAIN) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_alarm_fallback),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** 双目标关闭时自动关每日开关并取消调度。 */
    fun rescheduleIfEnabled() {
        if (!binding.switchDaily.isChecked) return
        if (callbacks.homeState() == 0 && callbacks.lockState() == 0) {
            binding.switchDaily.isChecked = false
            WallpaperPrefs.prefs(activity)
                .edit()
                .putBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, false)
                .apply()
            AutoWallpaperScheduler.cancelScheduling(activity)
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_auto_need_target),
                Toast.LENGTH_LONG,
            ).show()
        } else {
            reportResult(AutoWallpaperScheduler.schedule(activity))
        }
    }

    /** 冷启动只校验目标并确保任务存在，不重置已运行中的周期。 */
    private fun ensureScheduleIfEnabled() {
        if (!binding.switchDaily.isChecked) return
        if (callbacks.homeState() == 0 && callbacks.lockState() == 0) {
            rescheduleIfEnabled()
        } else {
            AutoWallpaperScheduler.scheduleIfEnabled(activity)?.let { reportResult(it) }
        }
    }

    /** 从设置页返回：修复丢失的任务；健康周期使用 UPDATE 保留原计时锚点。 */
    suspend fun reconcileOnResume() {
        if (!binding.switchDaily.isChecked) return
        if (callbacks.homeState() == 0 && callbacks.lockState() == 0) {
            rescheduleIfEnabled()
            return
        }
        AutoWallpaperScheduler.reconcileOnResume(activity)?.let { reportResult(it) }
    }
}
