package com.kuroshimira.nyanpasu.ui

import android.content.Context
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome

internal data class RefreshHint(val summary: String, val detail: String)

/** 1.2.17 persisted rendered text, not an outcome. Only infer a cause for exact, known messages. */
internal fun Context.legacyRefreshSummary(detail: String): String {
    val reasons = listOf(
        R.string.refresh_source_timeout to R.string.hint_timeout,
        R.string.refresh_offline to R.string.hint_offline,
        R.string.refresh_download_failed to R.string.hint_download,
        R.string.refresh_lock_download_failed to R.string.hint_download,
        R.string.refresh_no_match to R.string.hint_no_match,
        R.string.refresh_no_lock_match to R.string.hint_no_match,
        R.string.refresh_need_target to R.string.hint_need_target,
        R.string.refresh_interrupted to R.string.hint_interrupted,
    )
    return getString(reasons.firstOrNull { (reason, _) ->
        detail == getString(reason) || detail == getString(R.string.refresh_result_reason,
            getString(R.string.refresh_result_neither), getString(reason))
    }?.second ?: R.string.hint_previous)
}

/** A partial system receipt matters more on the home screen than the underlying error. */
internal fun Context.refreshFailureMessage(outcome: WallpaperJobOutcome): RefreshHint {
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
    val summary = when {
        home || lock -> result
        outcome.failureKind == WallpaperFailureKind.NETWORK -> R.string.hint_offline
        outcome.failureKind == WallpaperFailureKind.TIMEOUT -> R.string.hint_timeout
        outcome.failureKind == WallpaperFailureKind.DOWNLOAD -> R.string.hint_download
        outcome.failureKind == WallpaperFailureKind.NO_MATCH -> R.string.hint_no_match
        outcome.failureKind == WallpaperFailureKind.PREVIEW -> R.string.hint_preview
        else -> R.string.refresh_result_neither
    }
    return RefreshHint(getString(summary), getString(R.string.refresh_result_reason, getString(result), getString(reason)))
}
