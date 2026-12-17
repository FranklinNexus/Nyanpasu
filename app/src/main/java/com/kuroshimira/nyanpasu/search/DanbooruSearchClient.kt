package com.kuroshimira.nyanpasu.search

import android.util.Log
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import java.net.URLEncoder
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

/** Danbooru JSON + Moe/Gel Booru 池兜底。 */
internal object DanbooruSearchClient {

    private const val POSTS_JSON = "https://danbooru.donmai.us/posts.json"
    private const val TAG = "SetuSearch"

    private data class Pick(val url: String, val pixivId: Long)

    suspend fun fetchPixiv(
        primaryTags: List<String>,
        softTags: Array<String>,
        styleValue: Int,
        r18Mode: Int,
        useSlider: Boolean,
        sliderRelaxed: Boolean,
        intentSourceTags: Array<String>,
        requirePixivId: Boolean,
        compactTags: Boolean,
        fetchPosts: suspend (String) -> String? = { AppHttpClient.getString(it) },
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
        acceptIdentity: (String) -> Boolean = acceptCandidate,
    ): String {
        val intentBlobLower = SearchScoring.intentBlob(intentSourceTags, primaryTags)
        val styleTags = if (useSlider) {
            SearchScoring.sliderTagGroup(SearchScoring.styleBand(styleValue), sliderRelaxed)
                ?.split('|').orEmpty()
        } else emptyList()
        val parts = ArrayList<String>()
        if (compactTags) {
            ratingClause(r18Mode)?.let { parts.add(it) }
            if (requirePixivId) parts.add("pixiv_id:>0")
            val raw =
                primaryTags.firstOrNull()?.trim()?.let { tok ->
                    if ("|" in tok) tok.substringBefore("|").trim() else tok
                }?.replace(' ', '_')?.lowercase()
            if (!raw.isNullOrEmpty()) parts.add(raw)
        } else {
            ratingClause(r18Mode)?.let { parts.add(it) }
            if (requirePixivId) parts.add("pixiv_id:>0")
            primaryTags.forEach { parts.addAll(tokenToTerms(it)) }
            if (primaryTags.isEmpty() && softTags.isNotEmpty() && Random.nextInt(100) < 40) {
                parts.addAll(tokenToTerms(softTags.random()))
            }
            for (spec in SearchNicheRegistry.specs) {
                if (spec.matchesIntentBlob(intentBlobLower)) {
                    spec.danbooruBoostOrs.forEach { parts.add(it) }
                }
            }
        }
        // A standalone style OR fits the anonymous two-tag limit. With required tags
        // preserve the original query; the response filter enforces style in both paths.
        if (styleTags.isNotEmpty() && primaryTags.isEmpty() && parts.all { ':' in it }) {
            parts.add(styleTags.singleOrNull() ?: styleTags.shuffled().take(2).sorted().joinToString(" ") { "~$it" })
        }
        val tagQuery = buildTagQuery(parts) ?: return ""
        val url = "$POSTS_JSON?limit=$PAGE_SIZE&tags=${encode(tagQuery)}"
        return try {
            BooruPageSearch(fetchPosts).find(
                url, "page", firstPage = 1, pageSize = PAGE_SIZE, selection = styleTags.joinToString("|"),
            ) { arr ->
                pickPage(arr, intentBlobLower, requirePixivId, r18Mode, styleTags, acceptCandidate, acceptIdentity)
            }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "danbooru failed type=${e.javaClass.simpleName}")
            ""
        }
    }

    suspend fun fetchBooruPool(
        primaryTags: List<String>,
        intentSourceTags: Array<String>,
        r18Mode: Int,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
        styleGroup: String? = null,
    ): String {
        val blob = SearchScoring.intentBlob(intentSourceTags, primaryTags)
        val niche = SearchNicheRegistry.specs.firstOrNull { it.matchesIntentBlob(blob) }
        val tags = poolQueries(primaryTags, niche?.fallbackSingles.orEmpty(), styleGroup)
        val rated = tags.map { tag -> BooruPoolClient.ratingSuffix(r18Mode)?.let { "$tag $it" } ?: tag }
        val pages = BooruPageSearch()
        var url = BooruPoolClient.fetchMoebooru(rated, r18Mode, acceptCandidate, pages)
        if (url.isEmpty()) {
            url = BooruPoolClient.fetchGelbooru(tags, r18Mode, acceptCandidate, pages)
        }
        return url
    }

    internal fun poolQueries(primary: List<String>, aliases: List<String>, styleGroup: String?): List<String> {
        val base = BooruPoolClient.buildTagCandidates(primary, aliases)
        if (styleGroup == null) return base
        val styles = styleGroup.split('|')
        return base.flatMap { tags -> styles.map { style -> "$tags $style" } }
    }

    private fun ratingClause(r18Mode: Int): String? =
        when (r18Mode) {
            0 -> "rating:general"
            1 -> "-rating:general"
            else -> "-rating:explicit"
        }

    private fun tokenToTerms(token: String): List<String> {
        val t = token.trim()
        if (t.isEmpty()) return emptyList()
        if ("|" in t) {
            val ors =
                t.split("|")
                    .map { it.trim().replace(' ', '_').lowercase() }
                    .filter { it.isNotEmpty() }
            if (ors.isEmpty()) return emptyList()
            return listOf(ors.joinToString(" ") { "~$it" })
        }
        return listOf(t.replace(' ', '_').lowercase())
    }

    private suspend fun pickPage(
        arr: JSONArray,
        intentBlobLower: String,
        requirePixivId: Boolean,
        appR18Mode: Int,
        styleTags: List<String>,
        acceptCandidate: (String) -> Boolean,
        acceptIdentity: (String) -> Boolean,
    ): String {
        val scored = ArrayList<Pair<Pick, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("is_deleted")) continue
            val ratingChar = o.optString("rating", "")
            if (ratingChar !in setOf("g", "s", "q", "e") || !TasteFilter.allows(o, requireTags = ratingChar != "g")) continue
            when (appR18Mode) {
                0 -> if (ratingChar != "g") continue
                2 -> if (ratingChar !in listOf("g", "s", "q")) continue
            }
            val pix = o.optLong("pixiv_id", 0L)
            if (requirePixivId && pix <= 0L) continue
            val fileUrl = o.optString("file_url", "")
            if (fileUrl.isEmpty()) continue
            val tagRaw = o.optString("tag_string", "")
            if (styleTags.isNotEmpty() && tagRaw.split(' ').none { it in styleTags }) continue
            // A Pixiv ID is a dedupe hint; the file itself can live on Danbooru's independent CDN.
            if (pix > 0L && !acceptIdentity("https://pixiv.cat/$pix.jpg")) continue
            val asset =
                SearchImageQuality.Asset(
                    url = fileUrl,
                    width = o.optInt("image_width", 0),
                    height = o.optInt("image_height", 0),
                    extension = o.optString("file_ext", ""),
                    variant = SearchImageQuality.Variant.ORIGINAL,
                    bytes = o.optLong("file_size", 0L),
                )
            val quality = SearchImageQuality.score(asset) ?: continue
            rememberBooruRenditions(o, asset)
            var sc = quality + SearchScoring.scoreTagsForNiches(tagRaw, intentBlobLower) * 15
            if (!requirePixivId && pix > 0L) sc += 3
            scored.add(Pick(fileUrl, pix) to sc)
        }
        if (scored.isEmpty()) return ""
        return pickFromScored(scored, acceptCandidate)
    }

    private suspend fun pickFromScored(
        scored: List<Pair<Pick, Int>>,
        acceptCandidate: (String) -> Boolean,
    ): String {
        // Keep random variety within a quality band, then try the next band if every
        // resolved URL has already been used. Do not resolve posts below a fresh hit.
        val ranked = scored.sortedByDescending { it.second }
        var start = 0
        while (start < ranked.size) {
            val cutoff = ranked[start].second - QUALITY_WINDOW
            var end = start + 1
            while (end < ranked.size && ranked[end].second >= cutoff) end++
            for ((pick, _) in ranked.subList(start, end).shuffled()) {
                val url = PixivIllustResolver.bestImageUrl(pick.pixivId, pick.url)
                if (acceptCandidate(url)) {
                    WallpaperImageIdentity.rememberDanbooruPixiv(url, pick.pixivId)
                    return url
                }
            }
            start = end
        }
        return ""
    }

    private fun encode(str: String): String =
        try {
            URLEncoder.encode(str, "UTF-8")
        } catch (_: Exception) {
            str
        }

    /** Anonymous Danbooru supports at most two non-metatag terms; random order currently returns 500. */
    internal fun buildTagQuery(parts: Iterable<String>): String? {
        val cleaned =
            parts.map { it.trim() }
                .filter { it.isNotEmpty() && it != "order:random" }
                .distinct()
        val realTagCount =
            cleaned.flatMap { it.split(Regex("\\s+")) }
                .count { token ->
                    val plain = token.removePrefix("-")
                    !plain.startsWith("rating:") && !plain.startsWith("pixiv_id:")
                }
        if (realTagCount > 2) return null
        return cleaned.joinToString(" ").takeIf { it.length <= 1500 }
    }

    private const val QUALITY_WINDOW = 6
    private const val PAGE_SIZE = 25
}
