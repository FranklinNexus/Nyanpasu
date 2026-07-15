package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard

/** 将匹配当前设置的预取槽串行消费为当前壁纸；cache miss 返回 null。 */
object PreparedWallpaperApplier {

    private const val TAG = "PreparedWallpaperApplier"

    suspend fun tryApply(
        context: Context,
        applyWallpaper: suspend (Context, Bitmap, Int, Int) -> WallpaperApplyResult =
            { applyContext, bitmap, homeState, lockState ->
                WallpaperApplier.applyForStates(
                    context = applyContext,
                    homeBitmap = bitmap,
                    homeState = homeState,
                    lockState = lockState,
                )
            },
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
                    invalidateSlot(prefs, prepared, slot)
                    return@repeat
                }

                var raw: Bitmap? = null
                var bitmap: Bitmap? = null
                try {
                    raw =
                        withContext(Dispatchers.IO) {
                            BitmapFactory.decodeFile(prepared.absolutePath)
                        }
                    val decoded = raw
                    if (decoded == null) {
                        invalidateSlot(prefs, prepared, slot)
                        return@repeat
                    }
                    val preparedBitmap =
                        ImageProcessor.downscaleIfNeeded(decoded, ImageProcessor.maxDownloadDimension(context))
                    bitmap = preparedBitmap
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
                        applyWallpaper(context, preparedBitmap, homeState, lockState)
                    if (!WallpaperPrefs.applyOutcomeComplete(homeState, lockState, applyResult)) {
                        invalidateSlot(prefs, prepared, slot)
                        return@repeat
                    }
                    if (!canConsume() ||
                        WallpaperPrefs.readHomeLockState(prefs) != (homeState to lockState) ||
                        WallpaperPrefs.prefetchSnapshotFingerprint(prefs) != expectedFingerprint
                    ) {
                        invalidateSlot(prefs, prepared, slot)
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
                            WallpaperFiles.saveBitmapSafely(context, preparedBitmap, destination)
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
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Discarding failed prepared slot=$slot", e)
                    invalidateSlot(prefs, prepared, slot)
                } finally {
                    bitmap?.takeIf { !it.isRecycled }?.recycle()
                    raw?.takeIf { it !== bitmap && !it.isRecycled }?.recycle()
                }
            }
            null
        }
    }

    private suspend fun invalidateSlot(
        prefs: android.content.SharedPreferences,
        prepared: java.io.File,
        slot: String,
    ) {
        withContext(Dispatchers.IO) { prepared.delete() }
        WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
    }
}
