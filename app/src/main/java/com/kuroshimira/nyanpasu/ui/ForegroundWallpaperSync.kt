package com.kuroshimira.nyanpasu.ui

import android.content.Context
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard

/** Work observers can request the same recovery many times while the screen is open. */
internal class ForegroundWallpaperSync(
    private val applyStored: suspend (Context, Int, Int) -> WallpaperApplyResult = WallpaperApplier::applyFromStoredFiles,
) {
    private var resumed = false
    private var lastAttempt: String? = null

    fun onResume() {
        resumed = true
        allowRetry()
    }

    fun onPause() { resumed = false }

    fun allowRetry() { lastAttempt = null }

    suspend fun syncIfNeeded(context: Context, home: Int, lock: Int) {
        if (!resumed || !WallpaperPrefs.needsSystemSync(context)) return
        WallpaperWriteGuard.withWriteLock {
            if (!resumed || WallpaperPrefs.readHomeLockState(WallpaperPrefs.prefs(context)) != (home to lock) ||
                !WallpaperPrefs.needsSystemSync(context)
            ) return@withWriteLock

            val snapshot = WallpaperPrefs.previewSnapshot(context, home, lock)
            if (snapshot == lastAttempt) return@withWriteLock
            // Claim before applying: a denial, decode failure, or partial result still used this attempt.
            lastAttempt = snapshot
            val result = applyStored(context, home, lock)
            WallpaperPrefs.markSystemSyncedIfComplete(context, home, lock, result)
        }
    }
}
