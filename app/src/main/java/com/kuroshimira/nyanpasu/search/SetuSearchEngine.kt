package com.kuroshimira.nyanpasu.search

import android.content.Context as AndroidContext
import android.util.Log
import com.kuroshimira.nyanpasu.network.NetworkEnvironment
import com.kuroshimira.nyanpasu.network.NetworkRoute
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * 图源分层搜索编排：Lolicon → Danbooru → Booru 降级；R18 见 [SearchR18Policy]。
 */
internal object SetuSearchEngine {

    private const val TAG = "SetuSearch"

    data class SearchResult(val url: String, val timedOut: Boolean, val downloadFailed: Boolean = false)

    data class Context(
        val styleValue: Int,
        val strictTags: Array<String>,
        val softTags: Array<String>,
        val recentUrls: Set<String> = emptySet(),
        val excludedDownloadHosts: Set<String> = emptySet(),
        val interactive: Boolean = false,
        // A foreground worker accepts a URL only after it owns decoded wallpaper pixels.
        val confirmCandidate: (suspend (String) -> Boolean)? = null,
    )

    private enum class SliderMode {
        OFF,
        STRICT,
        RELAXED,
    }

    private data class FetchProfile(val slider: SliderMode) {
        val useSlider: Boolean get() = slider != SliderMode.OFF
        val sliderRelaxed: Boolean get() = slider == SliderMode.RELAXED
    }

    suspend fun searchDetailed(androidCtx: AndroidContext, searchCtx: Context, primaryR18: Int): SearchResult {
        BooruPageCursors.attach(androidCtx)
        val route = NetworkEnvironment.classify(androidCtx)
        Log.d(TAG, "search route=${NetworkEnvironment.logLabel(route)}")
        val normalized = searchCtx.copy(recentUrls = searchCtx.recentUrls.mapTo(HashSet(), WallpaperImageIdentity::dedupeKey))
        val mode = primaryR18.takeIf { it in 0..2 } ?: 0
        return if (normalized.interactive) {
            InteractiveSourceSearch.find(normalized, mode, route)
        } else searchWithRoute(normalized, mode, route)
    }

    private suspend fun searchWithRoute(
        searchCtx: Context,
        primaryR18: Int,
        route: NetworkRoute,
    ): SearchResult {
        val budget = SearchTierBudget(SearchTierBudget.TOTAL_MS)
        fun result(url: String): SearchResult = SearchResult(url, url.isEmpty() && budget.didTimeOut())
        if (searchCtx.strictTags.isEmpty()) {
            if (searchCtx.softTags.isNotEmpty()) {
                val preferredCtx =
                    searchCtx.copy(
                        strictTags = searchCtx.softTags,
                        softTags = emptyArray(),
                    )
                val preferredVariants =
                    (
                        TagExpander.expand(searchCtx.softTags) +
                            searchCtx.softTags.flatMap { TagExpander.expand(arrayOf(it)) }
                    ).distinct().take(MAX_PREFERRED_VARIANTS)
                val noStyleProfile = listOf(FetchProfile(SliderMode.OFF))
                budget.run(SearchTierBudget.PREFERRED_FRESH_MS) {
                    firstNonEmpty(
                        preferredCtx,
                        primaryR18,
                        preferredVariants,
                        noStyleProfile,
                        searchCtx.recentUrls,
                        attemptsPerCell = 1,
                        route,
                    )
                }?.let { return result(it) }
            }
            val fallback = budget.run(SearchTierBudget.TOTAL_MS) {
                withIndependentPortraitSource(
                    primaryMode = primaryR18,
                    hasRequiredTags = searchCtx.strictTags.isNotEmpty(),
                    route = route,
                    primary = { fallbackUntagged(searchCtx, primaryR18, searchCtx.recentUrls, route) },
                    independent = { WallhavenSearchClient.fetch { accept(it, searchCtx.recentUrls) } },
                )
            } ?: ""
            return result(fallback)
        }

        val variants = TagExpander.expand(searchCtx.strictTags)
        val sliderAllowed = !TagExpander.isConflictWithSlider(searchCtx.strictTags)
        val profileLadder = buildProfileLadder(sliderAllowed, hasStrictTags = true)
        val recent = searchCtx.recentUrls
        budget.run(SearchTierBudget.TIER1_MS) {
            firstNonEmpty(searchCtx, primaryR18, variants, profileLadder, recent, attemptsPerCell = 1, route)
        }?.let { return result(it) }

        if (searchCtx.softTags.isNotEmpty()) {
            budget.run(SearchTierBudget.TIER1A_MS) {
                searchStrictWithSoftHints(searchCtx, primaryR18, variants, profileLadder, recent, route)
            }?.let { return result(it) }
        }

        for (r18 in SearchR18Policy.tierEscalations(primaryR18)) {
            if (!budget.hasTime()) break
            coroutineContext.ensureActive()
            budget.run(SearchTierBudget.TIER2_MS / 2) {
                firstNonEmpty(searchCtx, r18, variants, profileLadder, recent, attemptsPerCell = 1, route)
            }?.let { return result(it) }
        }

        // Required tags are an explicit user constraint. A timeout/no-match must not silently
        // replace it with an unrelated slider-only or untagged wallpaper.
        return result("")
    }

    /** Give the user's style search a head start. A slow or empty primary must not exhaust the whole deadline. */
    internal suspend fun withIndependentPortraitSource(
        primaryMode: Int,
        hasRequiredTags: Boolean,
        route: NetworkRoute,
        primary: suspend () -> String,
        independent: suspend () -> String,
        headStartMs: Long = 6_000L,
    ): String {
        if (route == NetworkRoute.OFFLINE) return ""
        if (primaryMode != 0 || hasRequiredTags) return primary()
        // The enclosing budget applies to both and cancels the losing request.
        return SetuFetchPipeline.hedgedFetch(hedgeDelayMs = headStartMs, primaryCall = primary, secondaryCall = independent)
    }

    private fun buildProfileLadder(sliderAllowed: Boolean, hasStrictTags: Boolean): List<FetchProfile> =
        buildList {
            if (!sliderAllowed) {
                add(FetchProfile(SliderMode.OFF))
                return@buildList
            }
            if (hasStrictTags) {
                add(FetchProfile(SliderMode.OFF))
                add(FetchProfile(SliderMode.RELAXED))
                add(FetchProfile(SliderMode.STRICT))
            } else {
                add(FetchProfile(SliderMode.STRICT))
                add(FetchProfile(SliderMode.OFF))
                add(FetchProfile(SliderMode.RELAXED))
            }
        }

    private suspend fun firstNonEmpty(
        ctx: Context,
        r18: Int,
        variants: List<List<String>>,
        profiles: List<FetchProfile>,
        recentUrls: Set<String>,
        attemptsPerCell: Int,
        route: NetworkRoute,
    ): String? {
        val candidateAccepted: (String) -> Boolean = { accept(it, recentUrls) }
        for (variant in variants) {
            coroutineContext.ensureActive()
            for (profile in profiles) {
                repeat(attemptsPerCell) {
                    val url =
                        SetuFetchPipeline.buildAndFetch(
                            variant,
                            ctx.softTags,
                            ctx.styleValue,
                            r18,
                            profile.useSlider,
                            profile.sliderRelaxed,
                            ctx.strictTags,
                            route,
                            acceptCandidate = candidateAccepted,
                        )
                    if (url.isNotEmpty()) {
                        Log.d(TAG, "hit r18=$r18 profile=$profile")
                        return url
                    }
                    delay(24)
                }
            }
        }
        return null
    }

    private suspend fun searchStrictWithSoftHints(
        ctx: Context,
        r18: Int,
        variants: List<List<String>>,
        profiles: List<FetchProfile>,
        recentUrls: Set<String>,
        route: NetworkRoute,
    ): String? {
        val candidateAccepted: (String) -> Boolean = { accept(it, recentUrls) }
        for (variant in variants) {
            coroutineContext.ensureActive()
            for (profile in profiles) {
                for (soft in ctx.softTags) {
                    val url =
                        SetuFetchPipeline.buildAndFetch(
                            primaryTags = variant,
                            softTags = arrayOf(soft),
                            styleValue = ctx.styleValue,
                            r18Mode = r18,
                            useSlider = profile.useSlider,
                            sliderRelaxed = profile.sliderRelaxed,
                            intentSourceTags = ctx.strictTags,
                            attachSoftTag = true,
                            route = route,
                            acceptCandidate = candidateAccepted,
                        )
                    if (url.isNotEmpty()) {
                        Log.d(TAG, "hit strict+soft")
                        return url
                    }
                    delay(18)
                }
            }
        }
        return null
    }

    private suspend fun fallbackUntagged(
        ctx: Context,
        primaryR18: Int,
        recentUrls: Set<String>,
        route: NetworkRoute,
    ): String {
        val freshCandidateAccepted: (String) -> Boolean = { accept(it, recentUrls) }
        for (r18 in SearchR18Policy.fallbackLoliconChain(primaryR18)) {
            coroutineContext.ensureActive()
            for (relaxed in listOf(false, true)) {
                repeat(2) {
                    val url =
                        SetuFetchPipeline.buildAndFetch(
                            emptyList(),
                            ctx.softTags,
                            ctx.styleValue,
                            r18,
                            useSlider = true,
                            sliderRelaxed = relaxed,
                            ctx.strictTags,
                            route,
                            acceptCandidate = freshCandidateAccepted,
                        )
                    if (url.isNotEmpty()) return url
                    delay(18)
                }
            }
            val bare =
                SetuFetchPipeline.buildAndFetch(
                    emptyList(),
                    ctx.softTags,
                    ctx.styleValue,
                    r18,
                    useSlider = false,
                    sliderRelaxed = false,
                    ctx.strictTags,
                    route,
                    acceptCandidate = freshCandidateAccepted,
                )
            if (bare.isNotEmpty()) return bare
            repeat(2) {
                val url = SetuFetchPipeline.fetchBare(r18, route, freshCandidateAccepted)
                if (url.isNotEmpty()) return url
            }
        }
        return ""
    }

    internal fun accept(url: String, recentUrls: Set<String>): Boolean {
        if (url.isEmpty()) return false
        if (!WallpaperUrlPolicy.isAllowed(url)) {
            Log.w(TAG, "reject disallowed url host")
            return false
        }
        if (recentUrls.isNotEmpty() && WallpaperImageIdentity.dedupeKey(url) in recentUrls) {
            Log.d(TAG, "reject recently used image")
            return false
        }
        return true
    }

    private const val MAX_PREFERRED_VARIANTS = 8
}
