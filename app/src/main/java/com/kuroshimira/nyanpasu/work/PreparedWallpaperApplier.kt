package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard

/** 将匹配当前设置的预取槽串行消费为当前壁纸；cache miss 返回 null。 */
object PreparedWallpaperApplier {

    suspend fun tryApply(
        context: Context,
        canConsume: () -> Boolean = { true },
    ): WallpaperJobOutcome? {
        return WallpaperWriteGuard.withWriteLock {
            if (!canConsume()) return@withWriteLock null
            val prefs = WallpaperPrefs.prefs(context)
            val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
            if (!WallpaperPrefs.canApplyWallpaper(prefs) ||
                WallpaperTargetMode.isDualMode(homeState, lockState)
            ) return@withWriteLock null
            val expectedFingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)

            repeat(2) {
                val prepared =
                    WallpaperFiles.firstReadyPrefetch(context, expectedFingerprint)
                        ?: return@withWriteLock null
                val slot = if (prepared.name == WallpaperFiles.BUFFER_B) "b" else "a"
                if (!prepared.exists() || prepared.length() == 0L ||
                    WallpaperPrefs.readBufferFingerprint(prefs, slot) != expectedFingerprint
                ) {
                    return@repeat
                }

                val raw =
                    withContext(Dispatchers.IO) {
                        BitmapFactory.decodeFile(prepared.absolutePath)
                    }
                if (raw == null) {
                    prepared.delete()
                    WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
                    return@repeat
                }
                val bitmap = ImageProcessor.downscaleIfNeeded(raw, ImageProcessor.maxDownloadDimension(context))
                try {
                    // Settings are not guarded by the file mutex, so revalidate immediately before
                    // touching WallpaperManager rather than using a WorkRequest snapshot.
                    val liveStates = WallpaperPrefs.readHomeLockState(prefs)
                    if (!canConsume() || liveStates != (homeState to lockState) ||
                        WallpaperPrefs.prefetchSnapshotFingerprint(prefs) != expectedFingerprint
                    ) {
                        return@withWriteLock null
                    }

                    WallpaperHistory.backup(context)
                    val applyResult =
                        WallpaperApplier.applyForStates(
                            context = context,
                            homeBitmap = bitmap,
                            homeState = homeState,
                            lockState = lockState,
                        )
                    if (!WallpaperPrefs.applyOutcomeComplete(homeState, lockState, applyResult)) {
                        return@withWriteLock WallpaperJobOutcome(ok = false, applyResult = applyResult)
                    }
                    if (!canConsume() ||
                        WallpaperPrefs.readHomeLockState(prefs) != (homeState to lockState) ||
                        WallpaperPrefs.prefetchSnapshotFingerprint(prefs) != expectedFingerprint
                    ) {
                        return@withWriteLock WallpaperJobOutcome.superseded()
                    }

                    val sourceUrl = WallpaperPrefs.readBufferSourceUrl(prefs, slot)
                    val destination = if (homeState > 0) WallpaperFiles.HOME else WallpaperFiles.LOCK
                    val promoted =
                        withContext(Dispatchers.IO) {
                            if (homeState > 0) {
                                WallpaperFiles.promotePrefetchToHome(context, prepared)
                            } else {
                                WallpaperFiles.promotePrefetchToLock(context, prepared)
                            }
                        }
                    if (!promoted) {
                        // WallpaperManager already accepted the bitmap. Preserve local/system
                        // consistency even if moving the prepared file itself failed.
                        withContext(Dispatchers.IO) {
                            WallpaperFiles.saveBitmapSafely(context, bitmap, destination)
                            prepared.delete()
                        }
                    }
                    if (WallpaperTargetMode.isSyncMode(homeState, lockState) && lockState > 0) {
                        withContext(Dispatchers.IO) {
                            WallpaperFiles.homeFile(context)
                                .copyTo(WallpaperFiles.lockFile(context), overwrite = true)
                        }
                    }
                    sourceUrl?.let { url ->
                        if (homeState > 0) WallpaperPrefs.saveHomeSourceUrl(prefs, url)
                        WallpaperPrefs.appendRecentFetchedUrl(prefs, url)
                    }
                    WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
                    WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, applyResult)
                    WallpaperPrefs.clearDualComplementCooldown(prefs)
                    return@withWriteLock WallpaperJobOutcome(ok = true, applyResult = applyResult)
                } finally {
                    bitmap.takeIf { !it.isRecycled }?.recycle()
                }
            }
            null
        }
    }
}
