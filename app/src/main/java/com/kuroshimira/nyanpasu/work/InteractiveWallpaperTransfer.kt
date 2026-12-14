package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.graphics.Bitmap
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.BundledArtwork
import com.kuroshimira.nyanpasu.network.MissingArtworkWindow
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch.Hosts
import com.kuroshimira.nyanpasu.search.PepperCarrotSource
import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Owns decoded foreground candidates until the runner takes the winner; previews never enter this store. */
internal class InteractiveWallpaperTransfer(
    private val search: WallpaperSearch,
    private val download: suspend (String) -> Bitmap?,
    private val missing: MissingArtworkWindow,
    private val canContinue: () -> Boolean,
    private val canReselect: () -> Boolean,
) : AutoCloseable {
    private val winners = ConcurrentHashMap<String, Bitmap>()
    private val deadline = System.nanoTime() + 52_000_000_000L
    private fun remainingMs() = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0)
    // Full sampled bitmaps are large; keep at most three distinct transfers alive on one device.
    private val slots = Semaphore(3)

    suspend fun select(
        context: Context, criteria: SetuSearchEngine.Context, mode: Int,
        preview: suspend (String) -> Unit = {},
    ): SetuSearchEngine.SearchResult {
        val excluded = ConcurrentHashMap.newKeySet<String>()
        val failedHosts = ConcurrentHashMap.newKeySet<String>()
        val triedBytes = AtomicBoolean()
        val previewLock = Mutex()
        var shown = ""
        suspend fun show(url: String, force: Boolean) = previewLock.withLock {
            // Don't flicker between speculative previews. Promote the actual winner, or the
            // first available thumbnail if the first provider had no preview.
            if (shown != url && (force || shown.isEmpty() ||
                WallpaperRenditions.thumbnail(shown) == null && WallpaperRenditions.thumbnail(url) != null)) {
                preview(url)
                shown = url
            }
        }

        var timedOut = false
        repeat(2) { round ->
            if (!canContinue()) return SetuSearchEngine.SearchResult("", false)
            val time = remainingMs()
            if (time < 1) return SetuSearchEngine.SearchResult("", true, triedBytes.get())
            val decoded = ConcurrentHashMap<String, Bitmap>()
            val seen = ConcurrentHashMap.newKeySet<String>()
            val avoid = criteria.recentUrls + excluded + missing.keys()
            val hosts = Hosts(failedHosts)
            val transfer: suspend (String) -> Boolean = transfer@{ url ->
                val packaged = PepperCarrotSource.bundledAsset(url) != null
                val local = packaged && BundledArtwork.assetPath(context, url) != null
                if (packaged && !local && !canReselect()) return@transfer false
                if ((!local && !hosts.allowsUrl(url)) || !WallpaperImageIdentity.differsFromAny(url, avoid) ||
                    !seen.add(WallpaperImageIdentity.dedupeKey(url))) return@transfer false
                suspend fun load(): Boolean {
                    if (!canContinue() || (!local && triedBytes.get() && !canReselect())) return false
                    show(url, false)
                    triedBytes.set(true)
                    val bitmap = download(url)
                    if (bitmap != null) decoded[url] = bitmap else {
                        val key = WallpaperImageIdentity.dedupeKey(url)
                        excluded.add(key)
                        if (!local && key !in missing.keys()) failedHosts.add(AppHttpClient.requestHost(url))
                    }
                    return bitmap != null
                }
                // A saturated network must not block a packaged asset waiting for an HTTP slot.
                if (local) load() else slots.withPermit { load() }
            }
            try {
                val result = withTimeoutOrNull(time.coerceAtMost(ROUND_MS)) {
                    val result = search(context, criteria.copy(
                        interactive = true, recentUrls = avoid, excludedDownloadHosts = failedHosts.toSet(),
                        confirmCandidate = transfer,
                    ), mode)
                    // Also support a metadata-only search implementation (including injected sources).
                    if (result.url.isNotEmpty() && result.url !in decoded.keys) {
                        if (transfer(result.url)) result else result.copy(url = "")
                    } else result
                }
                currentCoroutineContext().ensureActive()
                timedOut = timedOut || result == null || result.timedOut
                // A provider can finish the decoded callback on the boundary of its listing deadline.
                // Every entry here already passed that provider's rating, tag and identity checks.
                val winner = result?.url?.takeIf(decoded::containsKey) ?: decoded.keys.firstOrNull()
                if (winner != null && canContinue()) {
                    show(winner, true)
                    decoded.remove(winner)?.let { winners[winner] = it }
                    return SetuSearchEngine.SearchResult(winner, timedOut = false)
                }
            } finally {
                decoded.values.forEach { if (!it.isRecycled) it.recycle() }
            }
            // Empty, fully completed listings are a real no-match. A timed-out search with
            // no URL still gets a fresh listing budget, just like a failed byte transfer.
            if (round == 0 && (triedBytes.get() || timedOut) && remainingMs() > 2_000L &&
                canContinue() && canReselect()) {
                if (shown.isNotEmpty()) show("", true)
            } else return SetuSearchEngine.SearchResult("", timedOut, triedBytes.get())
        }
        return SetuSearchEngine.SearchResult("", timedOut, triedBytes.get())
    }

    fun take(url: String): Bitmap? = winners.remove(url)

    override fun close() {
        winners.values.forEach { if (!it.isRecycled) it.recycle() }
        winners.clear()
    }

    private companion object { const val ROUND_MS = 24_000L }
}
