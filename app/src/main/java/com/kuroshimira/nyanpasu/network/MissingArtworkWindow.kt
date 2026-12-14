package com.kuroshimira.nyanpasu.network

import android.os.SystemClock

/** Short-lived exclusions for missing assets, separate from the user's displayed-image history. */
internal class MissingArtworkWindow(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val entries = LinkedHashMap<String, Long>()

    @Synchronized fun keys(): Set<String> {
        val time = now()
        entries.entries.removeAll { it.value <= time }
        return entries.keys.toSet()
    }

    @Synchronized fun record(url: String, statuses: List<Int?>) {
        if (statuses.isEmpty()) return
        val cooldownMs = when {
            statuses.all(::isMissingStatus) -> 30 * 60_000L
            // A public asset denied on this route may work later (for example after switching Wi-Fi).
            // Skip only this artwork for the next transfer, never store it as displayed or permanently missing.
            statuses.all { it == 403 || isMissingStatus(it) } -> 90_000L
            else -> return
        }
        val key = WallpaperImageIdentity.dedupeKey(url)
        entries.remove(key)
        entries[key] = now() + cooldownMs
        if (entries.size > 128) entries.remove(entries.keys.first())
    }

    companion object {
        val session = MissingArtworkWindow()
        fun isMissingStatus(status: Int?) = status == 404 || status == 410
    }
}
