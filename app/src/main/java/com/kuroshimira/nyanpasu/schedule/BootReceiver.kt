package com.kuroshimira.nyanpasu.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.WorkManager
import com.kuroshimira.nyanpasu.work.BackgroundPrefetchScheduler
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 开机 / 应用更新后恢复调度；系统时钟变化时重排 Daily 7:00。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appContext = context.applicationContext
        val upgradeRefill =
            if (intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED) BackgroundPrefetchScheduler.refillDualAfterUpgrade(appContext)
            else null
        val result =
            when (intent?.action) {
                Intent.ACTION_BOOT_COMPLETED -> {
                    AutoWallpaperScheduler.scheduleIfEnabled(appContext)
                }
                Intent.ACTION_MY_PACKAGE_REPLACED -> {
                    // 广播只发给被替换的应用，通常不携带 data；不要因 null 跳过恢复调度。
                    AutoWallpaperScheduler.scheduleIfEnabled(appContext)
                }
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                -> AutoWallpaperScheduler.onWallClockChanged(appContext)

                else -> null
            }
        val uniqueWorkName =
            when (result) {
                ScheduleResult.PERIODIC -> AutoWallpaperScheduler.WORK_PERIODIC
                ScheduleResult.DAILY_FALLBACK_CHAIN -> AutoWallpaperScheduler.WORK_DAILY_CHAIN
                else -> null
            }
        if (uniqueWorkName == null && upgradeRefill == null) return

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // The query is queued after enqueueUniqueWork on WorkManager's serial executor,
                // providing a bounded persistence barrier before the broadcast is released.
                if (uniqueWorkName != null) {
                    WorkManager.getInstance(appContext)
                        .getWorkInfosForUniqueWork(uniqueWorkName)
                        .get(PERSIST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                } else {
                    upgradeRefill?.result?.get(PERSIST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Timed out waiting for restored schedule=$uniqueWorkName", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
        const val PERSIST_TIMEOUT_SECONDS = 8L
    }
}
