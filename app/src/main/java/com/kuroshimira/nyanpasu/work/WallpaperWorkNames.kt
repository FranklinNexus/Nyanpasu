package com.kuroshimira.nyanpasu.work

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager

/** WorkManager 唯一任务名与标签：手动 / 闹钟 / 周期 apply 分队列。 */
object WallpaperWorkNames {

    /** 手动 Refresh 专用队列；闹钟自动换壁纸用 [APPLY_AUTO]，避免与 REPLACE 互斥。 */
    const val APPLY_URGENT = "wallpaper_apply_urgent"

    /** 粉蓝/蓝粉：主屏已有图，仅补齐锁屏图（不与手动 Refresh 抢队列）。 */
    const val APPLY_DUAL_COMPLEMENT = "wallpaper_apply_dual_complement"

    /** Daily 闹钟触发的一次性自动 apply。 */
    const val APPLY_AUTO = "wallpaper_apply_auto"

    /** 6/12/24 小时 ticker 投递的一次性 apply；失败重试不得污染周期时钟。 */
    const val APPLY_PERIODIC = "wallpaper_apply_periodic"

    const val AUTO_PERIODIC = "AUTO_JOB"

    /** Daily 7:00 无精确闹钟时的 OneTime 链。 */
    const val AUTO_DAILY_CHAIN = "AUTO_DAILY_CHAIN"

    const val TAG_MANUAL_REFRESH = "MANUAL_REFRESH"
    const val TAG_DUAL_COMPLEMENT = "DUAL_COMPLEMENT"
    /** 闹钟 / 一次性自动换壁纸任务 */
    const val TAG_AUTO_WALLPAPER = "AUTO_WALLPAPER"
    /** v1.2.4 及更早版本的周期 WallpaperWorker 标签，仅用于平滑迁移。 */
    const val TAG_AUTO_PERIODIC = "AUTO_WALLPAPER_PERIODIC"
    /** 不联网、始终成功的 6/12/24 小时周期 ticker。 */
    const val TAG_AUTO_PERIODIC_TICK = "AUTO_WALLPAPER_PERIODIC_TICK"
    /** ticker 投递的实际自动换壁纸任务。 */
    const val TAG_AUTO_PERIODIC_APPLY = "AUTO_WALLPAPER_PERIODIC_APPLY"
    /** Daily 7:00 WorkManager 链（无精确闹钟） */
    const val TAG_DAILY_CHAIN = "AUTO_WALLPAPER_DAILY_CHAIN"

    /** 迁移前任务名，冷启动时取消以免孤儿任务写盘。 */
    const val LEGACY_MANUAL = "urgent_wallpaper"
    const val LEGACY_AUTO_ALARM = "auto_wallpaper_run"

    fun prefetchWorkName(slot: String): String = "prefetch_wallpaper_$slot"

    fun cancelLegacyApplyWorks(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(LEGACY_MANUAL)
        wm.cancelUniqueWork(LEGACY_AUTO_ALARM)
    }

    fun isManualApplyActive(infos: List<WorkInfo>): Boolean =
        infos.any {
            it.tags.contains(TAG_MANUAL_REFRESH) &&
                (it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED)
        }

    /** 排队或退避中的手动任务不能永久吞掉后续自动更新。 */
    fun isManualApplyRunning(infos: List<WorkInfo>): Boolean =
        infos.any {
            it.tags.contains(TAG_MANUAL_REFRESH) && it.state == WorkInfo.State.RUNNING
        }

    fun isManualApplyBlockingAuto(
        infos: List<WorkInfo>,
        activeManualId: java.util.UUID?,
        activeManualIsStale: Boolean,
    ): Boolean =
        infos.any {
            it.tags.contains(TAG_MANUAL_REFRESH) &&
                (it.state == WorkInfo.State.RUNNING ||
                    (it.state == WorkInfo.State.ENQUEUED &&
                        it.id == activeManualId &&
                        !activeManualIsStale))
        }

    fun isApplyUrgentActive(infos: List<WorkInfo>): Boolean =
        infos.any {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
        }

    /** 仅正在执行的后台 apply 会暂时占用写入资源；受约束/退避的 ENQUEUED 不应锁死手动按钮。 */
    fun isApplyRunning(infos: List<WorkInfo>): Boolean =
        infos.any { it.state == WorkInfo.State.RUNNING }

    fun isOtherApplyRunning(infos: List<WorkInfo>, excludeId: java.util.UUID? = null): Boolean =
        infos.any { it.id != excludeId && it.state == WorkInfo.State.RUNNING }
}
