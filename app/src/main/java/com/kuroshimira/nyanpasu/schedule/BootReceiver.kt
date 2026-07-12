package com.kuroshimira.nyanpasu.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机 / 应用更新后恢复调度；系统时钟变化时重排 Daily 7:00。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                AutoWallpaperScheduler.scheduleIfEnabled(context.applicationContext)
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // 广播只发给被替换的应用，通常不携带 data；不要因 null 跳过恢复调度。
                AutoWallpaperScheduler.scheduleIfEnabled(context.applicationContext)
            }
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> AutoWallpaperScheduler.onWallClockChanged(context.applicationContext)
        }
    }
}
