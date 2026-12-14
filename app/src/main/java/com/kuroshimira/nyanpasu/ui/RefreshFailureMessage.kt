package com.kuroshimira.nyanpasu.ui

import android.content.Context
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome

/** Use the system's per-screen receipt, even when the whole operation failed. */
internal fun Context.refreshFailureMessage(outcome: WallpaperJobOutcome): String {
    val (home, lock) = outcome.applyResult
    val result = when {
        home && lock -> R.string.refresh_result_both
        home -> R.string.refresh_result_home
        lock -> R.string.refresh_result_lock
        else -> R.string.refresh_result_neither
    }
    val reason = when (outcome.failureKind) {
        WallpaperFailureKind.PREVIEW -> R.string.refresh_preview_failed
        WallpaperFailureKind.NETWORK -> R.string.refresh_offline
        WallpaperFailureKind.TIMEOUT -> R.string.refresh_source_timeout
        WallpaperFailureKind.DOWNLOAD -> if (outcome.lockDownloadFailed) R.string.refresh_lock_download_failed else R.string.refresh_download_failed
        WallpaperFailureKind.NO_MATCH -> if (outcome.lockSearchFailed) R.string.refresh_no_lock_match else R.string.refresh_no_match
        WallpaperFailureKind.NONE -> when {
            home && !lock -> R.string.refresh_lock_rejected
            lock && !home -> R.string.refresh_home_rejected
            else -> R.string.refresh_apply_failed
        }
    }
    return getString(R.string.refresh_result_reason, getString(result), getString(reason))
}
