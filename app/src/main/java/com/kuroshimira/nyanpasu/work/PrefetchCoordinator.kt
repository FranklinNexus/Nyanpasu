package com.kuroshimira.nyanpasu.work

import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 双缓冲预取：文件 I/O、迁移、空槽补队；通过 [Callbacks] 与 Activity / WorkManager 解耦。
 */
class PrefetchCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun enqueuePrefetch(slot: String)
        fun enqueueUrgentDownload()
        fun enqueueLockComplement()
        fun reloadPreview()
        fun onWallpaperApplyFailed(message: String)
    }

    private var lastRefillAtMs = 0L

    fun migrateIfNeeded() {
        WallpaperFiles.migrateLegacyBuffer(context)
        purgeStalePrefetchSlots()
    }

    /** Tag/口味变更后作废旧预取图，避免 Instant Load 仍用旧偏好。 */
    fun invalidatePrefetchSlots() {
        WallpaperFiles.clearPrefetchBuffers(context)
        WallpaperPrefs.clearBufferSourceUrls(WallpaperPrefs.prefs(context))
        listOf("a", "b").forEach { slot ->
            WorkManager.getInstance(context).cancelUniqueWork(WallpaperWorkNames.prefetchWorkName(slot))
        }
    }

    fun hasAppliedWallpaper(): Boolean {
        val prefs = WallpaperPrefs.prefs(context)
        val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
        if (WallpaperTargetMode.isDualMode(homeState, lockState)) {
            return WallpaperFiles.isDualWallpaperComplete(context)
        }
        if (homeState > 0 && WallpaperFiles.hasHomeWallpaper(context)) return true
        if (lockState > 0) {
            val lock = WallpaperFiles.lockFile(context)
            return lock.exists() && lock.length() > 0L
        }
        return false
    }

    /** 预取完成 / 冷启动：尝试 buffer 或 lock-only 预取，必要时 urgent 下载。 */
    private suspend fun applyPrefetchIfNeeded(fallbackToUrgent: Boolean) {
        if (!WallpaperFiles.isDualWallpaperComplete(context)) {
            val prefs = WallpaperPrefs.prefs(context)
            val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
            if (WallpaperTargetMode.isDualMode(homeState, lockState) &&
                WallpaperFiles.hasHomeWallpaper(context)
            ) {
                callbacks.enqueueLockComplement()
                return
            }
            callbacks.enqueueUrgentDownload()
            return
        }
        if (hasAppliedWallpaper()) return
        val outcome =
            try {
                PreparedWallpaperApplier.tryApply(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Prepared wallpaper apply failed", e)
                callbacks.onWallpaperApplyFailed(context.getString(R.string.error_wallpaper_sync_failed))
                return
            }
        if (outcome != null) {
            if (outcome.ok) {
                callbacks.reloadPreview()
                refillEmptySlots(force = true)
            } else {
                callbacks.onWallpaperApplyFailed(context.getString(R.string.error_apply_generic))
            }
            return
        }
        if (fallbackToUrgent) {
            callbacks.enqueueUrgentDownload()
        } else {
            refillEmptySlots(force = true)
        }
    }

    fun maybeApplyToPreview() {
        scope.launch { applyPrefetchIfNeeded(fallbackToUrgent = false) }
    }

    fun ensureInitialWallpaper() {
        scope.launch { applyPrefetchIfNeeded(fallbackToUrgent = true) }
    }

    /** 仅真正的 Home/Lock 异色模式需要两张图。 */
    fun requiresDualWallpaperDownload(): Boolean =
        !WallpaperFiles.isDualWallpaperComplete(context)

    /** @param force true 时跳过 debounce（如用户手动 Refresh 成功后补槽） */
    fun refillEmptySlots(force: Boolean = false) {
        if (!force) {
            val now = System.currentTimeMillis()
            synchronized(refillLock) {
                if (now - lastRefillAtMs < REFILL_DEBOUNCE_MS) return
                lastRefillAtMs = now
            }
        } else {
            synchronized(refillLock) { lastRefillAtMs = System.currentTimeMillis() }
        }
        val prefs = WallpaperPrefs.prefs(context)
        if (!WallpaperPrefs.canApplyWallpaper(prefs)) return
        val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
        if (WallpaperTargetMode.isDualMode(homeState, lockState)) return
        migrateIfNeeded()
        purgeStalePrefetchSlots()
        for (slot in listOf("a", "b")) {
            val f = WallpaperFiles.bufferFile(context, slot)
            if (!f.exists() || f.length() == 0L) {
                callbacks.enqueuePrefetch(slot)
            }
        }
    }

    /** 清除指纹不匹配或无指纹的旧预取文件，避免 refill 误判槽位已满。 */
    private fun purgeStalePrefetchSlots() {
        val prefs = WallpaperPrefs.prefs(context)
        val expected = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        for (slot in listOf("a", "b")) {
            val f = WallpaperFiles.bufferFile(context, slot)
            if (!f.exists() || f.length() == 0L) continue
            val slotFp = WallpaperPrefs.readBufferFingerprint(prefs, slot)
            if (slotFp == null || slotFp != expected) {
                Log.d(TAG, "Purging stale prefetch slot=$slot fp=$slotFp expected=$expected")
                f.delete()
                WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
            }
        }
    }

    companion object {
        private const val TAG = "PrefetchCoordinator"
        private const val REFILL_DEBOUNCE_MS = 30_000L
        private val refillLock = Any()
    }
}
