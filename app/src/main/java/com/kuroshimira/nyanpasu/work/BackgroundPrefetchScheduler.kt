package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.content.SharedPreferences
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A/B hold two successive single-image refreshes, or one independent home/lock pair. */
object BackgroundPrefetchScheduler {

    internal fun isSlotReady(context: Context, prefs: SharedPreferences, slot: String, expected: String): Boolean =
        WallpaperFiles.isPrefetchFresh(WallpaperFiles.bufferFile(context, slot)) &&
            WallpaperPrefs.readBufferFingerprint(prefs, slot) == expected

    /** Non-destructive hint for the offline button; the consumer validates both images under the lock. */
    fun hasPreparedForTargets(context: Context): Boolean {
        val prefs = WallpaperPrefs.prefs(context)
        val (home, lock) = WallpaperPrefs.readHomeLockState(prefs)
        if (!WallpaperPrefs.canApplyWallpaper(prefs)) return false
        val expected = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        val slots = listOf("a", "b")
        return if (WallpaperTargetMode.isDualMode(home, lock)) slots.all { isSlotReady(context, prefs, it, expected) }
        else slots.any { isSlotReady(context, prefs, it, expected) }
    }

    /** Inspect bytes and their metadata together; a producer publishes them in two steps under this lock. */
    internal suspend fun emptySlots(context: Context): List<String> = withContext(Dispatchers.IO) {
        WallpaperWriteGuard.withWriteLock {
            WallpaperFiles.migrateLegacyBuffer(context)
            val prefs = WallpaperPrefs.prefs(context)
            val expected = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
            listOf("a", "b").filterNot { slot ->
                val ready = isSlotReady(context, prefs, slot, expected)
                if (!ready) {
                    val file = WallpaperFiles.bufferFile(context, slot)
                    if (file.exists()) file.delete()
                    WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
                }
                ready
            }
        }
    }

    suspend fun refillEmpty(context: Context) {
        val appContext = context.applicationContext
        val prefs = WallpaperPrefs.prefs(appContext)
        if (!WallpaperPrefs.canApplyWallpaper(prefs)) return
        enqueueSlots(appContext, emptySlots(appContext))
    }

    /** Earlier versions never populated a dual reserve. Warm it without waiting for the first timer or UI launch. */
    internal fun refillDualAfterUpgrade(context: Context): Operation? {
        val prefs = WallpaperPrefs.prefs(context)
        val (home, lock) = WallpaperPrefs.readHomeLockState(prefs)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs) || !WallpaperTargetMode.isDualMode(home, lock)) return null
        // Do not inspect/mutate files in the broadcast. Workers recheck freshness and current settings.
        return enqueueSlots(context.applicationContext, listOf("a", "b"))
    }

    private fun enqueueSlots(appContext: Context, slots: List<String>): Operation? {
        if (slots.isEmpty()) return null
        val constraints =
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
        val workManager = WorkManager.getInstance(appContext)
        var lastEnqueue: Operation? = null
        for (slot in slots) {
            val input =
                workDataOf(
                    "IS_URGENT" to false,
                    "COMPLEMENT_LOCK_ONLY" to false,
                    "BUFFER_SLOT" to slot,
                )
            val request =
                OneTimeWorkRequestBuilder<WallpaperWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                    .setInputData(input)
                    .build()
            lastEnqueue = workManager.enqueueUniqueWork(
                WallpaperWorkNames.prefetchWorkName(slot),
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
        return lastEnqueue
    }
}
