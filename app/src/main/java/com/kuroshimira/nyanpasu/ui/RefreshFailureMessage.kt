package com.kuroshimira.nyanpasu.ui

import android.content.Context
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome

internal data class RefreshHint(val summary: String, val detail: String)

/** 1.2.17 persisted rendered text, not an outcome. Only infer a cause for exact, known messages. */
internal fun Context.legacyRefreshSummary(detail: String): String {
    // These are persisted 1.2.17 values; current UI wording can change independently.
    val summary = when (detail.removePrefix("壁纸未更新。")) {
        "图源响应超时，请稍后点 Refresh 重试。" -> R.string.hint_timeout
        "未连接网络，请连接 Wi-Fi 或移动网络后再点 Refresh。" -> R.string.hint_offline
        "图片未下载完成，图源可能已超时。请稍后点 Refresh 重试。",
        "锁屏图片未下载完成，图源可能已超时。请稍后点 Refresh 重试。" -> R.string.hint_download
        "没有找到符合当前筛选的新图。可稍后点 Refresh，或调整标签和造型偏好。",
        "没有找到不同的锁屏图，试试减少标签后再点 Refresh。" -> R.string.hint_no_match
        "请先开启 Home 或 Lock，再点 Refresh。" -> R.string.hint_need_target
        "本次刷新没有返回结果，请再点一次 Refresh。" -> R.string.hint_interrupted
        else -> R.string.hint_previous
    }
    return getString(summary)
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
