package com.kuroshimira.nyanpasu.search

import android.util.Log
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.NetworkEnvironment
import com.kuroshimira.nyanpasu.network.NetworkRoute
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import java.net.URLEncoder
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Lolicon /setu/v2 多镜像拉取。 */
internal object LoliconSearchClient {

    private const val NUM = 16
    private const val TAG = "SetuSearch"
    private data class ScoredEntry(
        val json: JSONObject,
        val assetUrl: String,
        val nicheScore: Int,
        val qualityScore: Int,
    )

    internal sealed interface MirrorResult {
        data class Hit(val url: String) : MirrorResult
        data object NoMatch : MirrorResult
        data object Failure : MirrorResult
    }

    suspend fun fetchTagged(
        primaryTags: List<String>,
        softTags: Array<String>,
        styleValue: Int,
        r18Mode: Int,
        useSlider: Boolean,
        sliderRelaxed: Boolean,
        intentSourceTags: Array<String>,
        route: NetworkRoute = NetworkRoute.NORMAL,
        attachSoftTag: Boolean = false,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
        singleListing: Boolean = false,
    ): String {
        val intentBlobLower = SearchScoring.intentBlob(intentSourceTags, primaryTags)
        val dropR18Items = SearchR18Policy.skipLoliconItemsMarkedR18(r18Mode)
        val band = SearchScoring.styleBand(styleValue)
        val primaryCount = primaryTags.count { it.isNotBlank() }
        if (primaryCount > maxPrimaryTags(useSlider, band, sliderRelaxed, attachSoftTag)) {
            Log.d(TAG, "skip lolicon: required tags exceed API slots")
            return ""
        }

        suspend fun tryOnce(aspect: Boolean): String =
            fetchPath(
                buildPath(
                    primaryTags,
                    softTags,
                    styleValue,
                    r18Mode,
                    useSlider,
                    sliderRelaxed,
                    withAspectRatio = aspect,
                    attachSoftTag = attachSoftTag,
                ),
                intentBlobLower,
                dropR18Items,
                route,
                acceptCandidate,
            )

        val portraitFirst = primaryTags.isEmpty()
        val first = tryOnce(aspect = portraitFirst)
        return if (singleListing || first.isNotEmpty()) first else tryOnce(aspect = !portraitFirst)
    }

    suspend fun fetchBare(
        r18Mode: Int,
        route: NetworkRoute = NetworkRoute.NORMAL,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
    ): String {
        val path =
            buildPath(
                primaryTags = emptyList(),
                softTags = emptyArray(),
                styleValue = WallpaperPrefs.DEFAULT_STYLE,
                r18Mode = r18Mode,
                useSlider = false,
                sliderRelaxed = false,
                withAspectRatio = false,
            )
        return fetchPath(path, "", SearchR18Policy.skipLoliconItemsMarkedR18(r18Mode), route, acceptCandidate)
    }

    private fun buildPath(
        primaryTags: List<String>,
        softTags: Array<String>,
        styleValue: Int,
        r18Mode: Int,
        useSlider: Boolean,
        sliderRelaxed: Boolean,
        withAspectRatio: Boolean,
        attachSoftTag: Boolean = false,
    ): String {
        val params = StringBuilder("?r18=$r18Mode&size=regular&size=original")
        val band = SearchScoring.styleBand(styleValue)
        val primarySlots = primaryTagSlots(primaryTags, useSlider, band, sliderRelaxed, attachSoftTag)
        primarySlots.forEach { params.append("&tag=${encode(it)}") }
        if (useSlider) {
            SearchScoring.sliderTagGroup(band, sliderRelaxed)?.let { params.append("&tag=${encode(it)}") }
        }
        if (attachSoftTag && softTags.isNotEmpty()) {
            params.append("&tag=${encode(softTags.first())}")
        }
        params.append("&excludeAI=true")
        if (withAspectRatio) params.append("&aspectRatio=lt1")
        params.append("&num=$NUM")
        return params.toString()
    }

    private fun primaryTagSlots(
        primaryTags: List<String>,
        useSlider: Boolean,
        band: SearchScoring.StyleBand,
        sliderRelaxed: Boolean,
        attachSoftTag: Boolean,
    ): List<String> {
        val mapped = primaryTags.map { it.trim() }.filter { it.isNotEmpty() }
        if (mapped.isEmpty()) return emptyList()
        val maxPrimary = maxPrimaryTags(useSlider, band, sliderRelaxed, attachSoftTag)
        return mapped.take(maxPrimary)
    }

    private fun maxPrimaryTags(
        useSlider: Boolean,
        band: SearchScoring.StyleBand,
        sliderRelaxed: Boolean,
        attachSoftTag: Boolean,
    ): Int {
        val sliderSlots = if (useSlider && SearchScoring.sliderTagGroup(band, sliderRelaxed) != null) 1 else 0
        val softSlots = if (attachSoftTag) 1 else 0
        return (3 - sliderSlots - softSlots).coerceAtLeast(0)
    }

    private suspend fun fetchPath(
        queryPath: String,
        intentBlobLower: String,
        dropMarkedR18: Boolean,
        route: NetworkRoute,
        acceptCandidate: (String) -> Boolean,
    ): String =
        fetchAcrossMirrors(NetworkEnvironment.loliconMirrorOrder(route)) { base ->
            fetchJson(base + queryPath, intentBlobLower, dropMarkedR18, route, acceptCandidate).also { result ->
                if (result is MirrorResult.Hit) {
                    Log.d(TAG, "lolicon mirror: $base route=${NetworkEnvironment.logLabel(route)}")
                }
            }
        }

    internal suspend fun fetchAcrossMirrors(
        bases: List<String>,
        fetch: suspend (String) -> MirrorResult,
    ): String {
        for (base in bases) {
            when (val result = fetch(base)) {
                is MirrorResult.Hit -> return result.url
                MirrorResult.NoMatch -> return ""
                MirrorResult.Failure -> Unit
            }
        }
        return ""
    }

    private suspend fun fetchJson(
        urlString: String,
        intentBlobLower: String,
        dropMarkedR18: Boolean,
        route: NetworkRoute,
        acceptCandidate: (String) -> Boolean,
    ): MirrorResult {
        return try {
            val response = AppHttpClient.getString(urlString) ?: return MirrorResult.Failure
            val dataArray = JSONObject(response).optJSONArray("data") ?: return MirrorResult.Failure
            pickRegularUrl(dataArray, intentBlobLower, dropMarkedR18, route, acceptCandidate)
                .takeIf { it.isNotEmpty() }
                ?.let { MirrorResult.Hit(it) }
                ?: MirrorResult.NoMatch
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "lolicon failed type=${e.javaClass.simpleName}")
            MirrorResult.Failure
        }
    }

    private suspend fun pickRegularUrl(
        dataArray: JSONArray,
        intentBlobLower: String,
        dropMarkedR18: Boolean,
        route: NetworkRoute,
        acceptCandidate: (String) -> Boolean,
    ): String {
        if (dataArray.length() == 0) return ""
        val entries = ArrayList<ScoredEntry>(dataArray.length())
        val relevance = SearchNicheRegistry.specs.any { it.matchesIntentBlob(intentBlobLower) }
        for (i in 0 until dataArray.length()) {
            val o = dataArray.optJSONObject(i) ?: continue
            if (o.opt("r18") !is Boolean) continue
            val markedR18 = o.getBoolean("r18")
            if ((dropMarkedR18 && markedR18) || !TasteFilter.allows(o, requireTags = markedR18)) continue
            val urls = o.optJSONObject("urls") ?: continue
            val reg = urls.optString("regular", "")
            val original = urls.optString("original", "")
            if (reg.isEmpty() && original.isEmpty()) continue
            val tagStr = joinTags(o.optJSONArray("tags"))
            val originalWidth = o.optInt("width", 0)
            val originalHeight = o.optInt("height", 0)
            val (regularWidth, regularHeight) =
                SearchImageQuality.scaledWithin(
                    originalWidth,
                    originalHeight,
                    1_200,
                )
            val asset =
                selectAssetForRoute(
                    regular =
                        SearchImageQuality.Asset(
                            url = reg,
                            width = regularWidth,
                            height = regularHeight,
                            variant = SearchImageQuality.Variant.REGULAR,
                        ),
                    original =
                        SearchImageQuality.Asset(
                            url = original,
                            width = originalWidth,
                            height = originalHeight,
                            extension = o.optString("ext", ""),
                            variant = SearchImageQuality.Variant.ORIGINAL,
                        ),
                    route = route,
                ) ?: continue
            val pid = o.optLong("pid", 0L)
            val identityUrl = if (pid > 0L) "https://pixiv.cat/$pid.jpg" else asset.url
            if (!acceptCandidate(identityUrl)) continue
            val quality = SearchImageQuality.score(asset) ?: continue
            entries.add(
                ScoredEntry(
                    json = o,
                    assetUrl = asset.url,
                    nicheScore = SearchScoring.scoreTagsForNiches(tagStr, intentBlobLower),
                    qualityScore = quality,
                ),
            )
        }
        if (entries.isEmpty()) return ""
        val eligible =
            if (relevance) {
                entries.filter { it.nicheScore > 0 }
            } else {
                entries
            }
        if (eligible.isEmpty()) {
            Log.w(TAG, "lolicon rejected candidates that drifted from required niche")
            return ""
        }
        val bestScore = eligible.maxOf { it.qualityScore + it.nicheScore * 15 }
        val pool = eligible.filter { it.qualityScore + it.nicheScore * 15 >= bestScore - QUALITY_WINDOW }
        return chosenUrl(pool[Random.nextInt(pool.size)], route)
    }

    private suspend fun chosenUrl(chosen: ScoredEntry, route: NetworkRoute): String {
        val pid = chosen.json.optLong("pid", 0L)
        chosen.json.optJSONObject("urls")?.let { urls ->
            if (chosen.assetUrl == urls.optString("regular"))
                WallpaperRenditions.rememberPixivOriginal(chosen.assetUrl, urls.optString("original"))
        }
        val preferMirror = NetworkEnvironment.preferPixivMirrorFirst(route)
        return PixivIllustResolver.bestImageUrl(pid, chosen.assetUrl, preferMirrorFirst = preferMirror)
    }

    private fun joinTags(tags: JSONArray?): String {
        if (tags == null || tags.length() == 0) return ""
        return buildString {
            for (i in 0 until tags.length()) {
                if (i > 0) append(' ')
                append(tags.optString(i))
            }
        }
    }

    private fun encode(str: String): String =
        try {
            URLEncoder.encode(str, "UTF-8")
        } catch (_: Exception) {
            str
        }

    internal fun selectAssetForRoute(
        regular: SearchImageQuality.Asset,
        original: SearchImageQuality.Asset,
        route: NetworkRoute,
    ): SearchImageQuality.Asset? {
        if (route == NetworkRoute.RESTRICTED || route == NetworkRoute.METERED) {
            SearchImageQuality.chooseBest(listOf(regular))?.let { return it }
        }
        return SearchImageQuality.chooseBest(listOf(original, regular))
    }

    private const val QUALITY_WINDOW = 6
}
