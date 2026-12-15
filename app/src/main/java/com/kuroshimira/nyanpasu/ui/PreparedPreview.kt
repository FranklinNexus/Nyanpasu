package com.kuroshimira.nyanpasu.ui

import android.content.Context
import android.graphics.Bitmap
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import com.kuroshimira.nyanpasu.work.BackgroundPrefetchScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A provisional view of the next prepared wallpaper. Never consumes a slot or records a display. */
internal object PreparedPreview {
    suspend fun load(context: Context, settings: String, generation: Long): Bitmap? = withContext(Dispatchers.IO) {
        WallpaperWriteGuard.withWriteLock {
            val prefs = WallpaperPrefs.prefs(context)
            if (!WallpaperPrefs.canApplyWallpaper(prefs) || WallpaperPrefs.prefetchSnapshotFingerprint(prefs) != settings ||
                WallpaperPrefs.readManualRefreshGeneration(prefs) != generation) return@withWriteLock null
            val (home, lock) = WallpaperPrefs.readHomeLockState(prefs)
            val dual = WallpaperTargetMode.isDualMode(home, lock)
            val slots = listOf("a", "b").filter { BackgroundPrefetchScheduler.isSlotReady(context, prefs, it, settings) }
            if (dual && slots.size != 2) return@withWriteLock null
            val ordered = if (dual) slots else slots.sortedBy { WallpaperFiles.bufferFile(context, it).lastModified() }
            val seen = WallpaperPrefs.readRecentImageFingerprints(prefs).toMutableSet()
            val urls = WallpaperPrefs.recentAppliedUrlsForDedup(prefs).toMutableSet()
            var first: Bitmap? = null
            try {
                for (slot in ordered) {
                    val url = WallpaperPrefs.readBufferSourceUrl(prefs, slot)
                    val hash = WallpaperPrefs.readBufferImageFingerprint(prefs, slot)
                    // Legacy slots without identity metadata are still eligible for a full apply check.
                    if (url == null || hash == null) return@withWriteLock null
                    if (!WallpaperImageIdentity.differsFromAny(url, urls) ||
                        WallpaperPrefs.isRecentImageFingerprint(hash, seen)) {
                        if (dual) return@withWriteLock null else continue
                    }
                    if (first == null) {
                        first = PreviewHelpers.decodeThumbnail(WallpaperFiles.bufferFile(context, slot))
                        if (first == null) { if (dual) return@withWriteLock null else continue }
                    }
                    if (!dual) break
                    seen.add(hash)
                    urls.add(url)
                }
                first.also { first = null }
            } finally { first?.recycle() }
        }
    }
}
