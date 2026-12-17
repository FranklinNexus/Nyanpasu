package com.kuroshimira.nyanpasu.ui

import android.content.Context
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome

internal data class RefreshHint(val summary: String, val detail: String)

/** Old versions persisted rendered messages. Translate only a recognized receipt and cause. */
internal fun Context.restoreRefreshHint(summary: String?, detail: String): RefreshHint {
    if (detail.none { it in '\u3400'..'\u9fff' } && summary != null && summary.none { it in '\u3400'..'\u9fff' })
        return RefreshHint(summary, detail)
    val prefix = detail.substringBefore("。", "")
    val receipt = when (prefix) {
        "仅主屏已确认更新",
        "仅主屏已更新" -> R.string.refresh_result_home
        "仅锁屏已确认更新",
        "仅锁屏已更新" -> R.string.refresh_result_lock
        "主屏与锁屏已更新" -> R.string.refresh_result_both
        "壁纸未更新" -> R.string.refresh_result_neither
        else -> null
    }
    val reason = when (if (receipt == null) detail else detail.substringAfter("。")) {
        "图源响应超时，请稍后点 Refresh 重试。",
        "图源响应超时，稍后再点「换一张」。" -> R.string.refresh_source_timeout
        "未连接网络，请连接 Wi-Fi 或移动网络后再点 Refresh。",
        "请连接 Wi-Fi 或移动网络，再点「换一张」。" -> R.string.refresh_offline
        "图片未下载完成，图源可能已超时。请稍后点 Refresh 重试。",
        "图片未下载完成，请稍后重试。" -> R.string.refresh_download_failed
        "锁屏图片未下载完成，图源可能已超时。请稍后点 Refresh 重试。",
        "锁屏图未下载完成，请稍后重试。" -> R.string.refresh_lock_download_failed
        "没有找到符合当前筛选的新图。可稍后点 Refresh，或调整标签和造型偏好。",
        "没有匹配的新图，可调整标签或造型偏好后重试。" -> R.string.refresh_no_match
        "没有找到不同的锁屏图，试试减少标签后再点 Refresh。",
        "没找到不同的锁屏图，可减少标签后重试。" -> R.string.refresh_no_lock_match
        "本地预览未保存完整，请检查可用空间后再点 Refresh。",
        "预览未保存完整，请检查剩余空间后重试。" -> R.string.refresh_preview_failed
        "锁屏未更新，请检查锁屏壁纸权限和杂志锁屏设置后再试。",
        "请检查锁屏壁纸权限或杂志锁屏设置。" -> R.string.refresh_lock_rejected
        "主屏未更新，请检查系统壁纸权限后再试。",
        "请检查系统是否允许更换主屏壁纸。" -> R.string.refresh_home_rejected
        "请检查系统是否允许更换壁纸，再点 Refresh 重试。",
        "请检查系统是否允许更换壁纸后重试。" -> R.string.refresh_apply_failed
        "请先开启 Home 或 Lock，再点 Refresh。",
        "请先选择主屏或锁屏，再点「换一张」。" -> R.string.refresh_need_target
        "本次刷新没有返回结果，请再点一次 Refresh。",
        "换图已中断，请再点一次「换一张」。" -> R.string.refresh_interrupted
        else -> null
    }
    val short = when (reason) {
        R.string.refresh_source_timeout -> R.string.hint_timeout
        R.string.refresh_offline -> R.string.hint_offline
        R.string.refresh_download_failed, R.string.refresh_lock_download_failed -> R.string.hint_download
        R.string.refresh_no_match, R.string.refresh_no_lock_match -> R.string.hint_no_match
        R.string.refresh_preview_failed -> R.string.hint_preview
        R.string.refresh_lock_rejected, R.string.refresh_home_rejected, R.string.refresh_apply_failed -> R.string.refresh_result_neither
        R.string.refresh_need_target -> R.string.hint_need_target
        R.string.refresh_interrupted -> R.string.hint_interrupted
        else -> R.string.hint_previous
    }
    val title = getString(receipt?.takeUnless { it == R.string.refresh_result_neither } ?: short)
    val explanation = when {
        reason != null && receipt != null -> getString(R.string.refresh_result_reason, getString(receipt), getString(reason))
        reason != null -> getString(reason)
        receipt != null -> getString(receipt)
        else -> getString(R.string.hint_past_detail)
    }
    return RefreshHint(title, explanation)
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
