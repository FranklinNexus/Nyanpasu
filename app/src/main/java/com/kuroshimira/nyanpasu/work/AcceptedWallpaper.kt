package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException

/** WallpaperApplier treats a disabled target as OK; receipts describe only actual writes. */
internal fun WallpaperApplyResult.acceptedTargets(homeState: Int, lockState: Int) =
    WallpaperApplyResult(homeOk = homeState > 0 && homeOk, lockOk = lockState > 0 && lockOk)

internal fun recordDisplayedArtwork(prefs: SharedPreferences, url: String?, fingerprint: WallpaperImageFingerprint,
    sample: WallpaperImageFingerprint? = null) {
    url?.let { WallpaperPrefs.appendRecentFetchedUrl(prefs, it) }
    if (sample != null && sample != fingerprint) WallpaperPrefs.appendRecentImageFingerprint(prefs, sample)
    WallpaperPrefs.appendRecentImageFingerprint(prefs, fingerprint)
}

internal fun acceptedPreviewFailure(
    context: Context, home: Int, lock: Int, accepted: WallpaperApplyResult, isCurrent: () -> Boolean, cause: Exception,
): WallpaperJobOutcome {
    if (cause is CancellationException) throw cause
    Log.e("AcceptedWallpaper", "System accepted wallpaper but could not save the preview", cause)
    if (!isCurrent()) return WallpaperJobOutcome.superseded(accepted)
    WallpaperPrefs.markPreviewUnsaved(context, home, lock)
    return WallpaperJobOutcome.previewFailed(accepted)
}

/** Encode/copy off to the side. Recheck the snapshot after the slow I/O, immediately before publishing. */
internal fun saveAcceptedPreview(
    context: Context,
    bitmap: Bitmap,
    name: String,
    isCurrent: () -> Boolean,
    prepared: File? = null,
): Boolean {
    if (!isCurrent()) return false
    val file = File(context.filesDir, name)
    val temp = File.createTempFile(name, ".tmp", context.filesDir)
    try {
        if (prepared != null && prepared.isFile) {
            prepared.copyTo(temp, overwrite = true)
        } else {
            temp.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Could not encode $name")
            }
        }
        if (!isCurrent()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } else if (!temp.renameTo(file)) {
            throw IOException("Could not replace $name")
        }
        return true
    } finally {
        temp.delete()
    }
}
