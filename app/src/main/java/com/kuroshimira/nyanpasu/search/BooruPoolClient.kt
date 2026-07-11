package com.kuroshimira.nyanpasu.search
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.EndpointHealthTracker

import android.util.Log
import java.net.URLEncoder
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

/**
 * 多线路 Booru 兜底：Moebooru 系 + Gelbooru 系，扩大 Tag 命中池。
 */
object BooruPoolClient {

    private const val TAG = "BooruPoolClient"

    private data class MoeSite(val endpoint: String, val ratingFilter: RatingFilter)

    private enum class RatingFilter { SAFE_ONLY, EXPLICIT_ONLY, ANY }

    private val MOE_PURE = listOf(
        MoeSite("https://konachan.net/post.json", RatingFilter.SAFE_ONLY),
    )

    private val MOE_NSFW = listOf(
        MoeSite("https://yande.re/post.json", RatingFilter.ANY),
    )

    private val MOE_MIX = listOf(
        MoeSite("https://yande.re/post.json", RatingFilter.ANY),
        MoeSite("https://konachan.net/post.json", RatingFilter.ANY),
    )

    /** Gelbooru 系 JSON API（免 OAuth）。 */
    private val GEL_PURE = listOf(
        "https://safebooru.org/index.php?page=dapi&s=post&q=index&json=1",
        "https://tbib.org/index.php?page=dapi&s=post&q=index&json=1",
    )

    private val GEL_NSFW = listOf(
        "https://xbooru.com/index.php?page=dapi&s=post&q=index&json=1",
    )

    suspend fun fetchMoebooru(tagCandidates: List<String>, r18Mode: Int): String {
        val sites =
            when (r18Mode) {
                0 -> MOE_PURE
                1 -> MOE_NSFW
                else -> MOE_MIX
            }
        for (tag in tagCandidates) {
            val query = tag.trim()
            if (query.isEmpty()) continue
            for (site in rankedMoeSites(sites)) {
                fetchMoeJson(site.endpoint, query, site.ratingFilter, r18Mode)?.let { return it }
            }
        }
        return ""
    }

    suspend fun fetchGelbooru(tagCandidates: List<String>, r18Mode: Int): String {
        val bases =
            when (r18Mode) {
                0 -> GEL_PURE
                1 -> GEL_NSFW
                else -> GEL_PURE + GEL_NSFW
            }
        for (tag in tagCandidates) {
            val normalized = normalizeGelbooruTagQuery(tag)
            if (normalized.isEmpty()) continue
            for (base in EndpointHealthTracker.rank(bases)) {
                fetchGelbooruJson(base, normalized, r18Mode)?.let { return it }
            }
        }
        return ""
    }

    fun buildTagCandidates(
        primaryTags: List<String>,
        fallbackSingles: List<String> = emptyList(),
    ): List<String> {
        val out = LinkedHashSet<String>()
        val groups =
            primaryTags.mapNotNull { raw ->
                raw.split('|')
                    .map { it.trim().replace(' ', '_').lowercase() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .takeIf { it.isNotEmpty() }
            }
        if (groups.isNotEmpty()) {
            var combinations = listOf(emptyList<String>())
            groups.forEach { alternatives ->
                combinations =
                    combinations.flatMap { prefix ->
                        alternatives.map { alternative -> prefix + alternative }
                    }.take(MAX_TAG_COMBINATIONS)
            }
            combinations.forEach { terms -> out.add(terms.joinToString(" ")) }
        }
        if (primaryTags.size <= 1) {
            fallbackSingles.forEach {
                val t = it.trim().replace(' ', '_').lowercase()
                if (t.isNotEmpty()) out.add(t)
            }
        }
        if (out.isEmpty()) out.add("1girl")
        return out.toList()
    }

    fun ratingSuffix(r18Mode: Int): String? =
        when (r18Mode) {
            0 -> "rating:safe"
            1 -> "rating:explicit"
            else -> "-rating:explicit"
        }

    private suspend fun fetchMoeJson(
        endpoint: String,
        tagQuery: String,
        filter: RatingFilter,
        r18Mode: Int,
    ): String? {
        return try {
            val urlStr = "$endpoint?limit=24&tags=${encode(tagQuery)}"
            val body = AppHttpClient.getString(urlStr) ?: return null
            val arr = JSONArray(body)
            pickMoeUrl(arr, filter, r18Mode)?.also {
                Log.d(TAG, "moe hit $endpoint tags=$tagQuery")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "moe $endpoint: ${e.message}")
            null
        }
    }

    private fun pickMoeUrl(arr: JSONArray, filter: RatingFilter, r18Mode: Int): String? {
        val ranked = ArrayList<Pair<String, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rt = normalizeMoeRating(o.optString("rating", ""))
            when (filter) {
                RatingFilter.SAFE_ONLY -> if (rt != "safe") continue
                RatingFilter.EXPLICIT_ONLY -> if (rt != "explicit") continue
                RatingFilter.ANY -> if (!moeRatingAllowed(rt, r18Mode)) continue
            }
            val width = o.optInt("width", 0)
            val height = o.optInt("height", 0)
            val best =
                SearchImageQuality.chooseBest(
                    listOf(
                        SearchImageQuality.Asset(
                            url = o.optString("jpeg_url", ""),
                            width = o.optInt("jpeg_width", width),
                            height = o.optInt("jpeg_height", height),
                            variant = SearchImageQuality.Variant.JPEG,
                        ),
                        SearchImageQuality.Asset(
                            url = o.optString("file_url", ""),
                            width = width,
                            height = height,
                            variant = SearchImageQuality.Variant.ORIGINAL,
                            bytes = o.optLong("file_size", 0L),
                        ),
                        SearchImageQuality.Asset(
                            url = o.optString("sample_url", ""),
                            width = o.optInt("sample_width", 0),
                            height = o.optInt("sample_height", 0),
                            variant = SearchImageQuality.Variant.SAMPLE,
                        ),
                    ),
                ) ?: continue
            ranked.add(best.url to (SearchImageQuality.score(best) ?: continue))
        }
        if (ranked.isEmpty()) return null
        val bestScore = ranked.maxOf { it.second }
        val pool = ranked.filter { it.second >= bestScore - QUALITY_WINDOW }
        return pool[Random.nextInt(pool.size)].first
    }

    private suspend fun fetchGelbooruJson(base: String, tag: String, r18Mode: Int): String? {
        return try {
            val urlStr = "$base&tags=${encode(tag)}&limit=24"
            val body = AppHttpClient.getString(urlStr) ?: return null
            val arr = JSONArray(body)
            val ranked = ArrayList<Pair<String, Int>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val rating = o.optString("rating", "").lowercase()
                if (!gelRatingAllowed(rating, r18Mode)) continue
                val asset =
                    SearchImageQuality.Asset(
                        url = o.optString("file_url", ""),
                        width = o.optInt("width", 0),
                        height = o.optInt("height", 0),
                        variant = SearchImageQuality.Variant.ORIGINAL,
                    )
                SearchImageQuality.score(asset)?.let { ranked.add(asset.url to it) }
            }
            ranked.takeIf { it.isNotEmpty() }?.let { candidates ->
                Log.d(TAG, "gel hit $base tag=$tag")
                val bestScore = candidates.maxOf { it.second }
                val pool = candidates.filter { it.second >= bestScore - QUALITY_WINDOW }
                pool[Random.nextInt(pool.size)]
                    .first
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "gel $base: ${e.message}")
            null
        }
    }

    private fun moeRatingAllowed(rating: String, r18Mode: Int): Boolean {
        val rt = normalizeMoeRating(rating)
        return when (r18Mode) {
            0 -> rt == "safe"
            1 -> rt != "safe"
            else -> rt != "explicit"
        }
    }

    /** Moebooru API 返回单字母分级（s/q/e），与 Danbooru 全名混用时需归一化。 */
    internal fun normalizeMoeRating(rating: String): String =
        when (rating.lowercase()) {
            "s", "safe" -> "safe"
            "q", "questionable" -> "questionable"
            "e", "explicit" -> "explicit"
            else -> rating.lowercase()
        }

    private fun gelRatingAllowed(rating: String, r18Mode: Int): Boolean =
        when (r18Mode) {
            0 -> rating !in EXPLICIT_GEL_RATINGS && rating != "q"
            1 -> true
            else -> rating !in EXPLICIT_GEL_RATINGS
        }

    private val EXPLICIT_GEL_RATINGS = setOf("explicit", "e")
    private const val MAX_TAG_COMBINATIONS = 12
    private const val QUALITY_WINDOW = 6

    private fun encode(str: String): String =
        try {
            URLEncoder.encode(str, "UTF-8")
        } catch (_: Exception) {
            str
        }

    internal fun normalizeGelbooruTagQuery(tag: String): String =
        tag.trim()
            .split(Regex("\\s+"))
            .map { it.trim().replace(' ', '_').lowercase() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    private fun rankedMoeSites(sites: List<MoeSite>): List<MoeSite> {
        val byEndpoint = sites.associateBy { it.endpoint }
        return EndpointHealthTracker.rank(sites.map { it.endpoint }).mapNotNull(byEndpoint::get)
    }
}
