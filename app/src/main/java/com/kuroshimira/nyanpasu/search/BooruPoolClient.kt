package com.kuroshimira.nyanpasu.search

import android.util.Log
import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import java.net.URI
import java.net.URLEncoder
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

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

    suspend fun fetchMoebooru(
        tagCandidates: List<String>,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
    ): String = fetchMoebooru(tagCandidates, r18Mode, acceptCandidate, BooruPageSearch())

    internal suspend fun fetchMoebooru(
        tagCandidates: List<String>,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean,
        pages: BooruPageSearch,
    ): String {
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
                fetchMoeJson(site.endpoint, query, site.ratingFilter, r18Mode, acceptCandidate, pages)?.let { return it }
            }
        }
        return ""
    }

    suspend fun fetchGelbooru(
        tagCandidates: List<String>,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
    ): String = fetchGelbooru(tagCandidates, r18Mode, acceptCandidate, BooruPageSearch())

    internal suspend fun fetchGelbooru(
        tagCandidates: List<String>,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean,
        pages: BooruPageSearch,
    ): String {
        val bases =
            when (r18Mode) {
                0 -> GEL_PURE
                1 -> GEL_NSFW
                else -> GEL_PURE + GEL_NSFW
            }
        for (tag in tagCandidates) {
            val query = buildGelbooruTagQuery(tag, r18Mode)
            if (query.isEmpty()) continue
            for (base in EndpointHealthTracker.rank(bases)) {
                fetchGelbooruJson(base, query, r18Mode, acceptCandidate, pages)?.let { return it }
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
        acceptCandidate: (String) -> Boolean,
        pages: BooruPageSearch,
    ): String? {
        return try {
            val urlStr = "$endpoint?limit=$PAGE_SIZE&tags=${encode(tagQuery)}"
            pages.find(urlStr, "page", firstPage = 1, pageSize = PAGE_SIZE) { arr ->
                pickMoeUrl(arr, filter, r18Mode, acceptCandidate)
            }?.also {
                Log.d(TAG, "moe hit $endpoint")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "moe $endpoint failed type=${e.javaClass.simpleName}")
            null
        }
    }

    private fun pickMoeUrl(
        arr: JSONArray,
        filter: RatingFilter,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean,
    ): String? {
        val ranked = ArrayList<Pair<String, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rt = normalizeMoeRating(o.optString("rating", ""))
            if (!TasteFilter.allows(o, requireTags = rt != "safe")) continue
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
            if (acceptCandidate(best.url)) {
                ranked.add(best.url to (SearchImageQuality.score(best) ?: continue))
                rememberBooruRenditions(o, best)
            }
        }
        if (ranked.isEmpty()) return null
        val bestScore = ranked.maxOf { it.second }
        val pool = ranked.filter { it.second >= bestScore - QUALITY_WINDOW }
        return pool[Random.nextInt(pool.size)].first
    }

    private suspend fun fetchGelbooruJson(
        base: String,
        tag: String,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean,
        pages: BooruPageSearch,
    ): String? {
        return try {
            val urlStr = "$base&tags=${encode(tag)}&limit=$PAGE_SIZE"
            pages.find(
                urlStr, "pid", firstPage = 0, pageSize = PAGE_SIZE,
                selection = r18Mode.toString(), readPosts = ::readGelPosts,
            ) { arr ->
                pickGelUrl(arr, r18Mode, sourceBase = base, acceptCandidate = acceptCandidate)
            }?.also {
                Log.d(TAG, "gel hit $base")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "gel $base failed type=${e.javaClass.simpleName}")
            null
        }
    }

    private fun readGelPosts(body: String): JSONArray {
        val json = body.trim()
        if (json == "null") return JSONArray()
        if (!json.startsWith("{")) return JSONArray(json)
        val envelope = JSONObject(json)
        envelope.optJSONArray("post")?.let { return it }
        // Some DAPI versions omit "post" for a valid empty page; preserve real API errors.
        if (envelope.optJSONObject("@attributes")?.optInt("count", -1) == 0) return JSONArray()
        return envelope.getJSONArray("post")
    }

    private fun moeRatingAllowed(rating: String, r18Mode: Int): Boolean {
        val rt = normalizeMoeRating(rating)
        return when (r18Mode) {
            0 -> rt == "safe"
            1 -> rt == "questionable" || rt == "explicit"
            else -> rt == "safe" || rt == "questionable"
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

    internal fun gelRatingAllowed(rating: String, r18Mode: Int): Boolean {
        val normalized =
            when (rating.trim().lowercase()) {
                "g", "general", "s", "safe" -> GelRating.SAFE
                "q", "questionable", "sensitive" -> GelRating.QUESTIONABLE
                "e", "explicit" -> GelRating.EXPLICIT
                else -> GelRating.UNKNOWN
            }
        return when (r18Mode) {
            0 -> normalized == GelRating.SAFE
            1 -> normalized != GelRating.UNKNOWN
            else -> normalized == GelRating.SAFE || normalized == GelRating.QUESTIONABLE
        }
    }

    internal fun pickGelUrl(
        arr: JSONArray,
        r18Mode: Int,
        sourceBase: String = "",
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
    ): String? {
        val ranked = ArrayList<Pair<String, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rating = o.optString("rating", "")
            if (!gelRatingAllowed(rating, r18Mode) ||
                !TasteFilter.allows(o, requireTags = rating.trim().lowercase() !in setOf("g", "general", "s", "safe"))) continue
            val asset =
                SearchImageQuality.Asset(
                    url = resolveGelFileUrl(o, sourceBase),
                    width = o.optInt("width", 0),
                    height = o.optInt("height", 0),
                    variant = SearchImageQuality.Variant.ORIGINAL,
                )
            if (acceptCandidate(asset.url)) SearchImageQuality.score(asset)?.let {
                ranked.add(asset.url to it)
                rememberBooruRenditions(o, asset)
            }
        }
        if (ranked.isEmpty()) return null
        val bestScore = ranked.maxOf { it.second }
        val pool = ranked.filter { it.second >= bestScore - QUALITY_WINDOW }
        return pool[Random.nextInt(pool.size)].first
    }

    internal fun resolveGelFileUrl(post: JSONObject, sourceBase: String): String {
        post.optString("file_url", "").trim().takeIf { it.isNotEmpty() }?.let { return it }
        val sourceHost = runCatching { URI(sourceBase).host?.lowercase() }.getOrNull()
        if (sourceHost != TBIB_HOST) return ""
        val directory = post.optInt("directory", -1)
        val image = post.optString("image", "").trim()
        if (directory < 0 || !TBIB_IMAGE_NAME.matches(image) || ".." in image) return ""
        val resolved = "https://$TBIB_HOST/images/$directory/$image"
        return resolved.takeIf { WallpaperUrlPolicy.isAllowed(it) }.orEmpty()
    }

    private enum class GelRating { SAFE, QUESTIONABLE, EXPLICIT, UNKNOWN }
    private const val TBIB_HOST = "tbib.org"
    private val TBIB_IMAGE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,255}")
    private const val MAX_TAG_COMBINATIONS = 12
    private const val PAGE_SIZE = 24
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

    internal fun buildGelbooruTagQuery(tag: String, r18Mode: Int): String {
        val normalized = normalizeGelbooruTagQuery(tag)
        if (normalized.isEmpty()) return ""
        return if (r18Mode == 0) "$normalized rating:general" else normalized
    }

    private fun rankedMoeSites(sites: List<MoeSite>): List<MoeSite> {
        val byEndpoint = sites.associateBy { it.endpoint }
        return EndpointHealthTracker.rank(sites.map { it.endpoint }).mapNotNull(byEndpoint::get)
    }
}
