package com.kuroshimira.nyanpasu.search

import com.kuroshimira.nyanpasu.network.AppHttpClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject

/** Anonymous SFW anime originals. The caller decides when an untagged result fits the request. */
internal object WallhavenSearchClient {
    private const val SEARCH = "https://wallhaven.cc/api/v1/search" +
        "?categories=010&purity=100&atleast=1080x1920&ratios=portrait&sorting=random"
    private const val CDN = "https://w.wallhaven.cc/full"
    private const val PAGE_SIZE = 24
    private val wallId = Regex("[a-z0-9]{6}")
    private val pool = Pool({ url -> AppHttpClient.getString(url) })
    private data class Post(val url: String, val id: String, val checkedTags: Boolean)

    suspend fun fetch(acceptCandidate: (String) -> Boolean): String = pool.fetch(acceptCandidate)

    /** Reuse unused rows across refreshes; concurrent home/lock requests consume different originals. */
    internal class Pool(
        private val get: suspend (String) -> String?,
        private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    ) {
        private val mutex = Mutex()
        private val pending = ArrayDeque<Post>()
        private val calls = ArrayDeque<Long>()
        private var lastRequestMs: Long? = null

        suspend fun fetch(acceptCandidate: (String) -> Boolean): String = withTimeoutOrNull(7_000L) {
            mutex.withLock {
                val elapsed = lastRequestMs?.let { nowMs() - it }
                if (elapsed != null && elapsed >= 300_000L) pending.clear()
                if (pending.isEmpty()) {
                    if (elapsed != null && elapsed < 2_000L) return@withLock ""
                    lastRequestMs = nowMs()
                    val body = getLimited(SEARCH) ?: return@withLock ""
                    pending.addAll(originals(body))
                }
                takeFresh(acceptCandidate).orEmpty()
            }
        }.orEmpty()

        // Official allowance is 45 calls/minute. Listings AND detail calls share the same window.
        private suspend fun getLimited(url: String): String? {
            val now = nowMs()
            while (calls.isNotEmpty() && now - calls.first() >= 60_000L) calls.removeFirst()
            if (calls.size >= 40) return null
            calls.addLast(now)
            return get(url)
        }

        private suspend fun takeFresh(acceptCandidate: (String) -> Boolean): String? {
            var detailUsed = false
            while (pending.isNotEmpty()) {
                val post = pending.removeFirst()
                if (!acceptCandidate(post.url)) continue
                if (post.checkedTags) return post.url
                if (detailUsed) {
                    pending.addFirst(post)
                    return null
                }
                detailUsed = true
                val body = getLimited("https://wallhaven.cc/api/v1/w/${post.id}") ?: return null
                val detail = try { JSONObject(body).optJSONObject("data") } catch (_: JSONException) { null }
                if (detail != null && detail.optString("id") == post.id && detail.optString("path") == post.url &&
                    detail.optString("category") == "anime" && detail.optString("purity") == "sfw" &&
                    TasteFilter.allows(detail, requireTags = true)) return post.url
            }
            return null
        }
    }

    private fun originals(body: String): List<Post> {
        val rows = try {
            JSONObject(body).optJSONArray("data")
        } catch (_: JSONException) {
            null
        } ?: return emptyList()
        val scored = mutableListOf<Pair<Post, Int>>()
        for (i in 0 until minOf(rows.length(), PAGE_SIZE)) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("category") != "anime" || row.optString("purity") != "sfw") continue
            val listedTags = (row.optJSONArray("tags")?.length() ?: 0) > 0
            if (!TasteFilter.allows(row, requireTags = listedTags)) continue
            val width = row.optInt("dimension_x")
            val height = row.optInt("dimension_y")
            if (width < 1080 || height < 1920 || width >= height) continue
            val id = row.optString("id")
            if (!wallId.matches(id)) continue
            val ext = when (row.optString("file_type")) {
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                else -> continue
            }
            val url = "$CDN/${id.take(2)}/wallhaven-$id.$ext"
            if (row.optString("path") != url) continue
            val asset = SearchImageQuality.Asset(
                url, width, height, ext, SearchImageQuality.Variant.ORIGINAL, row.optLong("file_size"),
            )
            val score = SearchImageQuality.score(asset) ?: continue
            scored.add(Post(url, id, listedTags) to score)
        }
        return scored.sortedByDescending { it.second }.map { it.first }.distinctBy { it.url }
    }
}
