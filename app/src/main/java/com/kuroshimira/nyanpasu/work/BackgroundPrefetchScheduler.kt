package com.kuroshimira.nyanpasu.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode

/** UI 不在前台时也维持单图模式的 prepared queue。 */
object BackgroundPrefetchScheduler {

    fun refillEmpty(context: Context) {
        val appContext = context.applicationContext
        val prefs = WallpaperPrefs.prefs(appContext)
        val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
        if (!WallpaperPrefs.canApplyWallpaper(prefs) ||
            WallpaperTargetMode.isDualMode(homeState, lockState)
        ) {
            return
        }
        val (strictTags, softTags) = WallpaperPrefs.readTags(prefs)
        val styleValue = prefs.getInt(WallpaperPrefs.KEY_STYLE, WallpaperPrefs.DEFAULT_STYLE)
        val r18Mode = prefs.getInt(WallpaperPrefs.KEY_R18_MODE, 0)
        val fingerprint =
            WallpaperPrefs.prefetchSnapshotFingerprint(
                styleValue = styleValue,
                r18Mode = r18Mode,
                homeState = homeState,
                lockState = lockState,
                strictTags = strictTags,
                softTags = softTags,
            )
        val constraints =
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
        val workManager = WorkManager.getInstance(appContext)
        for (slot in listOf("a", "b")) {
            val file = WallpaperFiles.bufferFile(appContext, slot)
            if (file.exists() && file.length() > 0L &&
                WallpaperPrefs.readBufferFingerprint(prefs, slot) == fingerprint
            ) {
                continue
            }
            WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
            val input =
                workDataOf(
                    "STYLE_VALUE" to styleValue,
                    "STRICT_TAGS" to strictTags,
                    "SOFT_TAGS" to softTags,
                    "HOME_STATE" to homeState,
                    "LOCK_STATE" to lockState,
                    "R18_MODE" to r18Mode,
                    "IS_URGENT" to false,
                    "COMPLEMENT_LOCK_ONLY" to false,
                    "BUFFER_SLOT" to slot,
                    "PREFETCH_FINGERPRINT" to fingerprint,
                )
            val request =
                OneTimeWorkRequestBuilder<WallpaperWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                    .setInputData(input)
                    .build()
            workManager.enqueueUniqueWork(
                WallpaperWorkNames.prefetchWorkName(slot),
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
