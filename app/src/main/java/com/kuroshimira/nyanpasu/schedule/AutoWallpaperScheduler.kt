package com.kuroshimira.nyanpasu.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** 调度结果，供 UI 提示用户（如 Daily 无精确闹钟权限时走 WorkManager 7:00 链）。 */
enum class ScheduleResult {
    DAILY_ALARM,
    PERIODIC,
    DAILY_FALLBACK_CHAIN,
}

/**
 * 自动换壁纸调度：Daily 7:00 优先使用可在 Doze 中触发的精确闹钟；
 * 无精确闹钟权限时用 OneTimeWork 链在 7:00 触发；6/12/24h 用 PeriodicWork。
 * Worker 在 IS_AUTO 时从 SharedPreferences 读最新配置。
 */
object AutoWallpaperScheduler {

    private const val TAG = "AutoWallpaperScheduler"

    const val WORK_PERIODIC = WallpaperWorkNames.AUTO_PERIODIC
    /** Daily 7:00 无精确闹钟时的 OneTime 链（每次执行后预约次日 7:00）。 */
    const val WORK_DAILY_CHAIN = WallpaperWorkNames.AUTO_DAILY_CHAIN
    const val ACTION_ALARM = "com.kuroshimira.nyanpasu.ACTION_AUTO_WALLPAPER_ALARM"
    private const val ALARM_REQUEST_CODE = 1001
    private const val DAILY_HOUR = 7
    private const val DAILY_MINUTE = 0

    private val INTERVAL_HOURS = intArrayOf(-1, 6, 12, 24)

    fun nextClockEpochMillis(hourOfDay: Int, minute: Int): Long {
        val now = Calendar.getInstance()
        val next = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hourOfDay)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (!next.after(now)) {
            next.add(Calendar.DAY_OF_MONTH, 1)
        }
        return next.timeInMillis.coerceAtLeast(now.timeInMillis + TimeUnit.MINUTES.toMillis(1))
    }

    fun millisUntilNextClock(hourOfDay: Int, minute: Int): Long =
        (nextClockEpochMillis(hourOfDay, minute) - System.currentTimeMillis())
            .coerceAtLeast(TimeUnit.MINUTES.toMillis(1))

    fun scheduleIfEnabled(context: Context): ScheduleResult? {
        val prefs = WallpaperPrefs.prefs(context)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs)) {
            cancelScheduling(context)
            return null
        }
        if (!WallpaperPrefs.canApplyWallpaper(prefs)) {
            cancelAll(context)
            return null
        }
        val selectedIndex = WallpaperPrefs.readScheduleIndex(prefs)
        return if (WallpaperPrefs.readScheduledIndex(prefs) == selectedIndex) {
            ensureScheduled(context, selectedIndex)
        } else {
            schedule(context)
        }
    }

    fun schedule(context: Context): ScheduleResult {
        val prefs = WallpaperPrefs.prefs(context)
        cancelScheduling(context)
        val scheduleIndex = WallpaperPrefs.readScheduleIndex(prefs)
        val result = if (scheduleIndex == 0) {
            if (scheduleDailyAlarm(context)) {
                cancelDailyWorkChain(context)
                ScheduleResult.DAILY_ALARM
            } else {
                Log.w(TAG, "Exact alarm unavailable; using WorkManager daily 7:00 chain")
                scheduleDailyWorkChain(context)
                ScheduleResult.DAILY_FALLBACK_CHAIN
            }
        } else {
            schedulePeriodicWork(context, scheduleIndex)
            ScheduleResult.PERIODIC
        }
        WallpaperPrefs.markScheduledIndex(prefs, scheduleIndex)
        return result
    }

    /**
     * 冷启动只补回被系统清理的任务。UPDATE 会保留 WorkManager 的周期计时锚点，
     * 同时允许应用升级后刷新 Worker 约束与标签。
     */
    private fun ensureScheduled(context: Context, scheduleIndex: Int): ScheduleResult {
        return if (scheduleIndex == 0) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_PERIODIC)
            if (scheduleDailyAlarm(context)) {
                cancelDailyWorkChain(context)
                ScheduleResult.DAILY_ALARM
            } else {
                scheduleDailyWorkChain(context, ExistingWorkPolicy.KEEP)
                ScheduleResult.DAILY_FALLBACK_CHAIN
            }
        } else {
            cancelDailyAlarm(context)
            cancelDailyWorkChain(context)
            schedulePeriodicWork(context, scheduleIndex, ExistingPeriodicWorkPolicy.UPDATE)
            ScheduleResult.PERIODIC
        }
    }

    /** 取消自动调度与自动 apply，不打断进行中的手动 Refresh。 */
    fun cancelScheduling(context: Context) {
        cancelDailyAlarm(context)
        cancelDailyWorkChain(context)
        WorkManager.getInstance(context).cancelUniqueWork(WORK_PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(WallpaperWorkNames.APPLY_AUTO)
        WallpaperWorkNames.cancelLegacyApplyWorks(context)
        WallpaperPrefs.clearScheduledIndex(WallpaperPrefs.prefs(context))
    }

    /** 清空壁纸目标时：连同 urgent 队列一并取消。 */
    fun cancelAll(context: Context) {
        cancelScheduling(context)
        WorkManager.getInstance(context).cancelUniqueWork(WallpaperWorkNames.APPLY_URGENT)
        WorkManager.getInstance(context).cancelUniqueWork(WallpaperWorkNames.APPLY_DUAL_COMPLEMENT)
    }

    fun onDailyAlarmFired(context: Context) {
        val prefs = WallpaperPrefs.prefs(context)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs) || !WallpaperPrefs.canApplyWallpaper(prefs)) {
            return
        }
        enqueueAutoWallpaperWork(context)
        if (WallpaperPrefs.readScheduleIndex(prefs) == 0) {
            if (!scheduleDailyAlarm(context)) {
                scheduleDailyWorkChain(context)
            }
        }
    }

    /**
     * 自动任务结束：Daily 链无论成败都预约次日 7:00；闹钟触发的 APPLY_AUTO 由 [onDailyAlarmFired] 预约。
     */
    fun onAutoWorkCompleted(context: Context, workerTags: Set<String>) {
        val prefs = WallpaperPrefs.prefs(context)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs)) return
        if (WallpaperPrefs.readScheduleIndex(prefs) != 0) return
        if (workerTags.contains(WallpaperWorkNames.TAG_AUTO_WALLPAPER)) return

        if (workerTags.contains(WallpaperWorkNames.TAG_DAILY_CHAIN)) {
            rescheduleDailyTick(context)
        }
    }

    /** 从设置返回时对齐 Daily 调度权限；不会重置 6/12/24h 的周期计时。 */
    fun reconcileOnResume(context: Context): ScheduleResult? {
        val prefs = WallpaperPrefs.prefs(context)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs) || !WallpaperPrefs.canApplyWallpaper(prefs)) {
            return null
        }
        if (WallpaperPrefs.readScheduleIndex(prefs) != 0) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (!alarmManager.canScheduleExactAlarms()) {
            cancelDailyAlarm(context)
            scheduleDailyWorkChain(context, ExistingWorkPolicy.KEEP)
            WallpaperPrefs.markScheduledIndex(prefs, 0)
            return ScheduleResult.DAILY_FALLBACK_CHAIN
        }
        return if (scheduleDailyAlarm(context)) {
            cancelDailyWorkChain(context)
            ScheduleResult.DAILY_ALARM
        } else {
            null
        }
    }

    /** 系统时间或时区变化后，只重排 Daily 7:00；6/12/24h 的周期锚点保持不变。 */
    fun onWallClockChanged(context: Context): ScheduleResult? {
        val prefs = WallpaperPrefs.prefs(context)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs) ||
            !WallpaperPrefs.canApplyWallpaper(prefs) ||
            WallpaperPrefs.readScheduleIndex(prefs) != 0
        ) {
            return null
        }

        cancelDailyAlarm(context)
        cancelDailyWorkChain(context)
        val result =
            if (scheduleDailyAlarm(context)) {
                ScheduleResult.DAILY_ALARM
            } else {
                scheduleDailyWorkChain(context)
                ScheduleResult.DAILY_FALLBACK_CHAIN
            }
        WallpaperPrefs.markScheduledIndex(prefs, 0)
        return result
    }

    private fun rescheduleDailyTick(context: Context) {
        if (scheduleDailyAlarm(context)) {
            cancelDailyWorkChain(context)
        } else {
            // The current daily worker is still RUNNING here. Append the next tick so we do not
            // cancel ourselves before returning the Result that releases the dependency.
            scheduleDailyWorkChain(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
    }

    fun enqueueAutoWallpaperWork(context: Context) {
        val request = OneTimeWorkRequestBuilder<WallpaperWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setInputData(
                workDataOf(
                    "IS_URGENT" to true,
                    "IS_AUTO" to true,
                ),
            )
            .addTag(WallpaperWorkNames.TAG_AUTO_WALLPAPER)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WallpaperWorkNames.APPLY_AUTO,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    private fun scheduleDailyWorkChain(
        context: Context,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
    ) {
        val delayMs = millisUntilNextClock(DAILY_HOUR, DAILY_MINUTE)
        val request = OneTimeWorkRequestBuilder<WallpaperWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setInputData(
                workDataOf(
                    "IS_URGENT" to true,
                    "IS_AUTO" to true,
                ),
            )
            .addTag(WallpaperWorkNames.TAG_DAILY_CHAIN)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_DAILY_CHAIN,
            policy,
            request,
        )
        Log.d(TAG, "Daily WorkManager chain scheduled in ${delayMs / 1000}s")
    }

    private fun cancelDailyWorkChain(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_DAILY_CHAIN)
    }

    private fun scheduleDailyAlarm(context: Context): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            return false
        }
        val triggerAt = nextClockEpochMillis(DAILY_HOUR, DAILY_MINUTE)
        val operation = alarmPendingIntent(context)
        val scheduled = tryScheduleExactAlarm {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                operation,
            )
        }
        if (scheduled) Log.d(TAG, "Daily alarm scheduled at $triggerAt")
        return scheduled
    }

    internal fun tryScheduleExactAlarm(schedule: () -> Unit): Boolean =
        try {
            schedule()
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm permission rejected while scheduling", e)
            false
        }

    private fun cancelDailyAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(alarmPendingIntent(context))
    }

    private fun schedulePeriodicWork(
        context: Context,
        scheduleIndex: Int,
        policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE,
    ) {
        val index = WallpaperPrefs.coerceScheduleIndex(scheduleIndex)
        val hours = INTERVAL_HOURS[index].toLong()
        val request = PeriodicWorkRequestBuilder<WallpaperWorker>(hours, TimeUnit.HOURS)
            .setInitialDelay(hours, TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setInputData(
                workDataOf(
                    "IS_URGENT" to true,
                    "IS_AUTO" to true,
                ),
            )
            .addTag(WallpaperWorkNames.TAG_AUTO_PERIODIC)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_PERIODIC,
            policy,
            request,
        )
        Log.d(TAG, "Periodic work scheduled every ${hours}h")
    }

    private fun alarmPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, AutoWallpaperAlarmReceiver::class.java).apply {
            action = ACTION_ALARM
        }
        return PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

}
