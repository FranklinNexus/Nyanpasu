package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Consume the oldest single image, or both slots together for independent home/lock targets. */
object PreparedWallpaperApplier {
    private const val TAG = "PreparedWallpaperApplier"

    private data class Slot(val id: String, val file: File) {
        fun invalidate(prefs: SharedPreferences) {
            WallpaperPrefs.clearBufferSourceUrl(prefs, id)
            try {
                file.delete()
            } catch (e: SecurityException) {
                Log.w(TAG, "Could not remove invalidated prepared slot=$id", e)
            }
        }
    }

    private data class Image(val slot: Slot, val bitmap: Bitmap, val url: String?, val hash: WallpaperImageFingerprint,
        val sampleHash: WallpaperImageFingerprint, val upgraded: Boolean)
    private data class Pending(val id: String, val source: String, val spec: WallpaperRenditions.Upgrade,
        val length: Long, val modified: Long, val settings: String, val generation: Long, val target: String)

    suspend fun tryApply(
        context: Context,
        applyWallpaper: suspend (Context, Bitmap, Int, Int, Bitmap?) -> WallpaperApplyResult = WallpaperApplier::applyForStates,
        backup: (Context) -> Unit = { WallpaperHistory.backup(it) },
        fetchOriginal: suspend (String) -> Bitmap? = { SameArtworkUpgrade.fetch(context, it) },
        canConsume: () -> Boolean = { true },
    ): WallpaperJobOutcome? = withContext(Dispatchers.IO) {
        val prefs = WallpaperPrefs.prefs(context)
        val pending = WallpaperWriteGuard.withWriteLock {
            if (!canConsume() || !WallpaperPrefs.canApplyWallpaper(prefs)) return@withWriteLock emptyList()
            val settings = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
            val generation = WallpaperPrefs.readManualRefreshGeneration(prefs)
            val (home, lock) = WallpaperPrefs.readHomeLockState(prefs)
            val dual = WallpaperTargetMode.isDualMode(home, lock)
            val slots = listOf("a", "b").map { Slot(it, WallpaperFiles.bufferFile(context, it)) }
                .filter { WallpaperFiles.isPrefetchFresh(it.file) && WallpaperPrefs.readBufferFingerprint(prefs, it.id) == settings }
            if (dual && slots.size != 2) return@withWriteLock emptyList()
            (if (dual) slots else slots.sortedBy { it.file.lastModified() }.take(1)).mapNotNull { slot ->
                val source = WallpaperPrefs.readBufferSourceUrl(prefs, slot.id) ?: return@mapNotNull null
                val spec = WallpaperPrefs.readBufferUpgrade(prefs, slot.id) ?: return@mapNotNull null
                Pending(slot.id, source, spec, slot.file.length(), slot.file.lastModified(), settings, generation,
                    if (home == 0 || (dual && slot.id == "b")) "lock" else "home")
            }
        }
        val hd = SameArtworkUpgrade.collect(context, pending.map { SameArtworkUpgrade.Request(it.source, it.spec, it.target) },
            "prepared", fetchOriginal)
        try { WallpaperWriteGuard.withWriteLock {
            if (!canConsume()) return@withWriteLock null
            if (pending.any { it.settings != WallpaperPrefs.prefetchSnapshotFingerprint(prefs) ||
                    it.generation != WallpaperPrefs.readManualRefreshGeneration(prefs) }) return@withWriteLock null
            if (!WallpaperPrefs.canApplyWallpaper(prefs)) return@withWriteLock null
            val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
            val dual = WallpaperTargetMode.isDualMode(homeState, lockState)
            val expected = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
            fun stillCurrent() = canConsume() && WallpaperPrefs.readHomeLockState(prefs) == (homeState to lockState) &&
                WallpaperPrefs.prefetchSnapshotFingerprint(prefs) == expected

            WallpaperFiles.migrateLegacyBuffer(context)
            val slots = listOf("a", "b").map { Slot(it, WallpaperFiles.bufferFile(context, it)) }
                .filter { slot ->
                    if (!WallpaperFiles.isPrefetchFresh(slot.file)) {
                        if (slot.file.exists()) slot.invalidate(prefs)
                        false
                    } else WallpaperPrefs.readBufferFingerprint(prefs, slot.id) == expected
                }
            if (slots.isEmpty() || (dual && slots.size < 2)) return@withWriteLock null
            // In dual mode A is always home and B is always lock, regardless of download order.
            val choices = if (dual) listOf(slots) else slots.sortedBy { it.file.lastModified() }.map { listOf(it) }
            WallpaperHistory.importRetainedSeenPictures(context)
            val recentHashes = WallpaperPrefs.readRecentImageFingerprints(prefs).toMutableSet()
            val currentFiles = listOfNotNull(
                WallpaperFiles.homeFile(context).takeIf { homeState > 0 },
                WallpaperFiles.lockFile(context).takeIf { lockState > 0 },
            )
            for (file in currentFiles) {
                WallpaperImageFingerprint.fromFile(file)?.let {
                    recentHashes.add(it)
                    WallpaperPrefs.appendRecentImageFingerprint(prefs, it)
                }
            }
            val recentUrls = WallpaperPrefs.recentAppliedUrlsForDedup(prefs)

            for (choice in choices) {
                if (!stillCurrent()) return@withWriteLock null
                val images = mutableListOf<Image>()
                var accepted: WallpaperApplyResult? = null
                try {
                    for (slot in choice) {
                        val url = WallpaperPrefs.readBufferSourceUrl(prefs, slot.id)
                        val repeatedUrl = url != null && (!WallpaperImageIdentity.differsFromAny(url, recentUrls) ||
                            images.any { it.url != null && WallpaperImageIdentity.isSameImage(url, it.url) })
                        if ((dual && url == null) || repeatedUrl) {
                            slot.invalidate(prefs)
                            break
                        }
                        val raw = BitmapFactory.decodeFile(slot.file.absolutePath)
                        if (raw == null) {
                            slot.invalidate(prefs)
                            break
                        }
                        val bitmap = ImageProcessor.downscaleIfNeeded(raw, ImageProcessor.maxDownloadDimension(context))
                        // Check the actual decoded pair even if legacy metadata was stale or incomplete.
                        val hash = WallpaperImageFingerprint.fromBitmap(bitmap)
                        fun seen(candidate: WallpaperImageFingerprint) =
                            WallpaperPrefs.isRecentImageFingerprint(candidate, recentHashes) ||
                                images.any { candidate.isNear(it.hash) || candidate.isNear(it.sampleHash) }
                        if (seen(hash)) {
                            bitmap.recycle()
                            slot.invalidate(prefs)
                            break
                        }
                        val snapshot = pending.firstOrNull { it.id == slot.id && it.source == url &&
                            it.length == slot.file.length() && it.modified == slot.file.lastModified() && it.spec == WallpaperPrefs.readBufferUpgrade(prefs, slot.id) }
                        val full = snapshot?.let { hd[it.source] }
                        val useHd = SameArtworkUpgrade.verified(full, hash)
                        if (useHd && full != null) {
                            bitmap.recycle()
                            val finalHash = WallpaperImageFingerprint.fromBitmap(full)
                            // Nearness is not transitive: an unseen sample can upgrade to an already displayed original.
                            if (seen(finalHash)) {
                                slot.invalidate(prefs)
                                break
                            }
                            images.add(Image(slot, full, url, finalHash, hash, true))
                        } else images.add(Image(slot, bitmap, url, hash, hash, false))
                        val target = if (homeState == 0 || (dual && slot.id == "b")) "lock" else "home"
                        SameArtworkUpgrade.trace(target, "prepared", if (useHd) "hd" else if (snapshot != null) "medium" else "cached",
                            if (useHd) "verified" else if (snapshot != null) "kept-sample" else "none")
                    }
                    if (images.size != choice.size) {
                        continue
                    }
                    if (!stillCurrent()) return@withWriteLock null
                    backup(context)
                    if (!stillCurrent()) return@withWriteLock null
                    val home = images.first()
                    val lock = images.getOrNull(1)
                    val result = applyWallpaper(context, home.bitmap, homeState, lockState, lock?.bitmap)
                    val actual = result.acceptedTargets(homeState, lockState)
                    if (!actual.homeOk && !actual.lockOk) {
                        choice.forEach { it.invalidate(prefs) }
                        continue
                    }
                    accepted = actual
                    // A partial system write also consumes this attempt. Never replay the pair.
                    if (dual) WallpaperPrefs.clearBufferSourceUrls(prefs)
                    else WallpaperPrefs.clearBufferSourceUrl(prefs, home.slot.id)
                    if (actual.homeOk || (actual.lockOk && lock == null)) recordDisplayedArtwork(prefs, home.url, home.hash, home.sampleHash)
                    if (actual.lockOk && lock != null) recordDisplayedArtwork(prefs, lock.url, lock.hash, lock.sampleHash)

                    if (!stillCurrent()) return@withWriteLock WallpaperJobOutcome.superseded(actual)
                    if (actual.homeOk) {
                        if (!saveAcceptedPreview(context, home.bitmap, WallpaperFiles.HOME, ::stillCurrent, home.slot.file.takeUnless { home.upgraded }) ||
                            !stillCurrent()
                        ) return@withWriteLock WallpaperJobOutcome.superseded(actual)
                        home.url?.let { WallpaperPrefs.saveHomeSourceUrl(prefs, it) }
                    }
                    if (actual.lockOk) {
                        val target = lock ?: home
                        if (!saveAcceptedPreview(context, target.bitmap, WallpaperFiles.LOCK, ::stillCurrent, target.slot.file.takeUnless { target.upgraded })) {
                            return@withWriteLock WallpaperJobOutcome.superseded(actual)
                        }
                    } else if (stillCurrent() && WallpaperPipeline.shouldInvalidateStoredLock(homeState, lockState, actual)) {
                        WallpaperFiles.lockFile(context).delete()
                    }
                    if (!stillCurrent()) return@withWriteLock WallpaperJobOutcome.superseded(actual)
                    if (!WallpaperPrefs.applyOutcomeComplete(homeState, lockState, result)) {
                        return@withWriteLock WallpaperJobOutcome(ok = false, applyResult = actual)
                    }
                    WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, result)
                    WallpaperPrefs.clearDualComplementCooldown(prefs)
                    return@withWriteLock WallpaperJobOutcome(ok = true, applyResult = actual)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    accepted?.let {
                        return@withWriteLock acceptedPreviewFailure(context, homeState, lockState, it, ::stillCurrent, e)
                    }
                    Log.w(TAG, "Failed to apply prepared wallpaper", e)
                    choice.forEach { it.invalidate(prefs) }
                } finally {
                    if (accepted != null) choice.forEach { it.invalidate(prefs) }
                    images.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                }
            }
            null
        } } finally { hd.values.forEach { if (!it.isRecycled) it.recycle() } }
    }
}
