package com.kuroshimira.nyanpasu.schedule

import android.content.SharedPreferences
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome

/** A single local receipt; IDs stay independent of the APK's compiled resource numbers. */
internal enum class AutoResult(val label: Int) {
    UPDATED(R.string.auto_result_updated), PARTIAL(R.string.auto_result_partial),
    OFFLINE(R.string.auto_result_offline), NO_MATCH(R.string.auto_result_no_match),
    TIMEOUT(R.string.auto_result_timeout), DOWNLOAD(R.string.auto_result_download),
    PREVIEW(R.string.error_preview_save), FAILED(R.string.auto_result_failed);

    companion object {
        fun from(job: WallpaperJobOutcome): AutoResult? = when {
            job.superseded -> null
            job.ok && !job.hasAcceptedTarget -> null
            job.failureKind == WallpaperFailureKind.PREVIEW -> PREVIEW
            job.ok && !job.lockDownloadFailed && !job.lockSearchFailed -> UPDATED
            job.hasAcceptedTarget -> PARTIAL
            job.failureKind == WallpaperFailureKind.NETWORK -> OFFLINE
            job.failureKind == WallpaperFailureKind.NO_MATCH -> NO_MATCH
            job.failureKind == WallpaperFailureKind.TIMEOUT -> TIMEOUT
            job.failureKind == WallpaperFailureKind.DOWNLOAD -> DOWNLOAD
            else -> FAILED
        }
    }
}

internal object LastAutoUpdate {
    fun save(prefs: SharedPreferences, result: AutoResult, now: Long = System.currentTimeMillis()) {
        prefs.edit().putLong("auto_receipt_time", now).putString("auto_receipt_result", result.name).apply()
    }
    fun read(prefs: SharedPreferences): Pair<Long, AutoResult>? {
        val time = prefs.getLong("auto_receipt_time", 0L)
        if (time <= 0L) return null
        val result = AutoResult.entries.find { it.name == prefs.getString("auto_receipt_result", null) } ?: return null
        return time to result
    }
}
