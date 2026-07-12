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

    data class Context(
        val styleValue: Int,
        val strictTags: Array<String>,
        val softTags: Array<String>,
        val recentUrls: Set<String> = emptySet(),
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

    suspend fun search(androidCtx: AndroidContext, searchCtx: Context, primaryR18: Int): String {
        val route = NetworkEnvironment.classify(androidCtx)
        Log.d(TAG, "search route=${NetworkEnvironment.logLabel(route)}")
        return searchWithRoute(searchCtx, primaryR18, route)
    }

    suspend fun searchDistinct(
        androidCtx: AndroidContext,
        searchCtx: Context,
        primaryR18: Int,
        avoidUrl: String,
    ): String {
        val route = NetworkEnvironment.classify(androidCtx)
        return searchDistinctOnce(searchCtx, avoidUrl) { patched ->
            searchWithRoute(patched, primaryR18, route, freshOnly = true)
        }
    }

    internal suspend fun searchDistinctOnce(
        searchCtx: Context,
        avoidUrl: String,
        search: suspend (Context) -> String,
    ): String {
        val patched = searchCtx.copy(recentUrls = searchCtx.recentUrls + avoidUrl)
        val url = search(patched)
        return url.takeIf { it.isNotEmpty() && !WallpaperImageIdentity.isSameImage(it, avoidUrl) }.orEmpty()
    }

    private suspend fun searchWithRoute(
        searchCtx: Context,
        primaryR18: Int,
        route: NetworkRoute,
        freshOnly: Boolean = false,
    ): String {
        val budget = SearchTierBudget(SearchTierBudget.TOTAL_MS)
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
                        preferFresh = true,
                        attemptsPerCell = 1,
                        route,
                    )
                }?.let { return it }
                if (!freshOnly) {
                    budget.run(SearchTierBudget.PREFERRED_ANY_MS) {
                        firstNonEmpty(
                            preferredCtx,
                            primaryR18,
                            preferredVariants,
                            noStyleProfile,
                            searchCtx.recentUrls,
                            preferFresh = false,
                            attemptsPerCell = 1,
                            route,
                        )
                    }?.let { return it }
                }
            }
            return budget.run(SearchTierBudget.TOTAL_MS) {
                fallbackUntagged(searchCtx, primaryR18, searchCtx.recentUrls, route)
            } ?: ""
        }

        val variants = TagExpander.expand(searchCtx.strictTags)
        val sliderAllowed = !TagExpander.isConflictWithSlider(searchCtx.strictTags)
        val profileLadder = buildProfileLadder(sliderAllowed, hasStrictTags = true)
        val recent = searchCtx.recentUrls
        budget.run(SearchTierBudget.TIER1_MS) {
            firstNonEmpty(searchCtx, primaryR18, variants, profileLadder, recent, preferFresh = true, attemptsPerCell = 1, route)
        }?.let { return it }

        if (searchCtx.softTags.isNotEmpty()) {
            budget.run(SearchTierBudget.TIER1A_MS) {
                searchStrictWithSoftHints(searchCtx, primaryR18, variants, profileLadder, recent, route)
            }?.let { return it }
        }

        if (!freshOnly) {
            budget.run(SearchTierBudget.TIER1B_MS) {
                firstNonEmpty(searchCtx, primaryR18, variants, profileLadder, recent, preferFresh = false, attemptsPerCell = 1, route)
            }?.let { return it }
        }

        for (r18 in SearchR18Policy.tierEscalations(primaryR18)) {
            if (!budget.hasTime()) break
            coroutineContext.ensureActive()
            budget.run(SearchTierBudget.TIER2_MS / 2) {
                firstNonEmpty(searchCtx, r18, variants, profileLadder, recent, preferFresh = true, attemptsPerCell = 1, route)
            }?.let { return it }
            if (!freshOnly) {
                budget.run(SearchTierBudget.TIER2_MS / 2) {
                    firstNonEmpty(searchCtx, r18, variants, profileLadder, recent, preferFresh = false, attemptsPerCell = 1, route)
                }?.let { return it }
            }
        }

        // Required tags are an explicit user constraint. A timeout/no-match must not silently
        // replace it with an unrelated slider-only or untagged wallpaper.
        return ""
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
        preferFresh: Boolean,
        attemptsPerCell: Int,
        route: NetworkRoute,
    ): String? {
        val candidateAccepted: (String) -> Boolean = { accept(it, recentUrls, preferFresh) }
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
        val candidateAccepted: (String) -> Boolean = { accept(it, recentUrls, preferFresh = true) }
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

    private suspend fun searchSliderOnly(
        ctx: Context,
        primaryR18: Int,
        recentUrls: Set<String>,
        route: NetworkRoute,
    ): String? {
        val freshCandidateAccepted: (String) -> Boolean = { accept(it, recentUrls, preferFresh = true) }
        val anyCandidateAccepted: (String) -> Boolean = { accept(it, recentUrls, preferFresh = false) }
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
            for (relaxed in listOf(false, true)) {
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
                        acceptCandidate = anyCandidateAccepted,
                    )
                if (url.isNotEmpty()) return url
                delay(18)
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
        val freshCandidateAccepted: (String) -> Boolean = { accept(it, recentUrls, preferFresh = true) }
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

    private fun accept(url: String, recentUrls: Set<String>, preferFresh: Boolean): Boolean {
        if (url.isEmpty()) return false
        if (!WallpaperUrlPolicy.isAllowed(url)) {
            Log.w(TAG, "reject disallowed url host")
            return false
        }
        if (preferFresh && recentUrls.isNotEmpty() &&
            !WallpaperImageIdentity.differsFromAny(url, recentUrls)
        ) {
            return false
        }
        return true
    }

    private const val MAX_PREFERRED_VARIANTS = 8
}
