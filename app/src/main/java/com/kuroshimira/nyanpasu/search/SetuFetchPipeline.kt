package com.kuroshimira.nyanpasu.search

import com.kuroshimira.nyanpasu.network.NetworkRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

/** Lolicon → Danbooru → Booru 池的串联编排。 */
internal object SetuFetchPipeline {

    private data class CandidateResult(val url: String, val accepted: Boolean)

    /** One matching query for one provider; foreground races these instead of chaining their timeouts. */
    suspend fun fetchInteractive(
        source: InteractiveSourceSearch.Source,
        tags: List<String>,
        intent: Array<String>,
        styleValue: Int,
        useStyle: Boolean,
        mode: Int,
        route: NetworkRoute,
        acceptFile: (String) -> Boolean,
        acceptIdentity: (String) -> Boolean,
    ): String = when (source) {
        InteractiveSourceSearch.Source.LOLICON -> LoliconSearchClient.fetchTagged(
            tags, emptyArray(), styleValue, mode, useStyle, false, intent, route,
            acceptCandidate = acceptFile, singleListing = true,
        )
        InteractiveSourceSearch.Source.DANBOORU -> DanbooruSearchClient.fetchPixiv(
            tags, emptyArray(), styleValue, mode, useStyle, false, intent,
            requirePixivId = false, compactTags = false,
            acceptCandidate = acceptFile, acceptIdentity = acceptIdentity,
        )
        InteractiveSourceSearch.Source.GELBOORU, InteractiveSourceSearch.Source.BOORU_POOL -> {
            val niche = SearchNicheRegistry.specs.firstOrNull { it.matchesIntentBlob(SearchScoring.intentBlob(intent, tags)) }
            val style = if (useStyle) SearchScoring.sliderTagGroup(SearchScoring.styleBand(styleValue), relaxed = false) else null
            val queries = DanbooruSearchClient.poolQueries(tags, niche?.fallbackSingles.orEmpty(), style)
            if (source == InteractiveSourceSearch.Source.GELBOORU) {
                BooruPoolClient.fetchGelbooru(queries, mode, acceptFile)
            } else {
                val rated = queries.map { tag -> BooruPoolClient.ratingSuffix(mode)?.let { "$tag $it" } ?: tag }
                BooruPoolClient.fetchMoebooru(rated, mode, acceptFile)
            }
        }
        InteractiveSourceSearch.Source.WALLHAVEN -> WallhavenSearchClient.fetch(acceptFile)
    }

    suspend fun buildAndFetch(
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
    ): String =
        hedgedFetch(
            acceptCandidate = acceptCandidate,
            primaryCall = {
                LoliconSearchClient.fetchTagged(
                        primaryTags,
                        softTags,
                        styleValue,
                        r18Mode,
                        useSlider,
                        sliderRelaxed,
                        intentSourceTags,
                        route,
                        attachSoftTag,
                        acceptCandidate,
                    )
            },
            secondaryCall = {
                fetchSecondary(primaryTags, softTags, styleValue, r18Mode, useSlider, sliderRelaxed, intentSourceTags, acceptCandidate)
            },
        )

    private suspend fun fetchSecondary(
        primaryTags: List<String>,
        softTags: Array<String>,
        styleValue: Int,
        r18Mode: Int,
        useSlider: Boolean,
        sliderRelaxed: Boolean,
        intentSourceTags: Array<String>,
        acceptCandidate: (String) -> Boolean,
    ): String {
        val tagged = primaryTags.isNotEmpty()
        val styleGroup = if (useSlider) SearchScoring.sliderTagGroup(SearchScoring.styleBand(styleValue), sliderRelaxed) else null
        suspend fun fetchPool(): String =
            DanbooruSearchClient.fetchBooruPool(primaryTags, intentSourceTags, r18Mode, acceptCandidate, styleGroup)
        var triedBooruPool = false
        var dan =
            DanbooruSearchClient.fetchPixiv(
                primaryTags,
                softTags,
                styleValue,
                r18Mode,
                useSlider,
                sliderRelaxed,
                intentSourceTags,
                requirePixivId = true,
                compactTags = false,
                acceptCandidate = acceptCandidate,
            )
        if (dan.isEmpty() && tagged) {
            dan = fetchPool()
            triedBooruPool = true
        }
        if (dan.isEmpty() && primaryTags.size <= 1) {
            dan =
                DanbooruSearchClient.fetchPixiv(
                    primaryTags,
                    softTags,
                    styleValue,
                    r18Mode,
                    useSlider,
                    sliderRelaxed,
                    intentSourceTags,
                    requirePixivId = false,
                    compactTags = true,
                    acceptCandidate = acceptCandidate,
                )
        }
        if (dan.isEmpty() && !triedBooruPool) {
            dan = fetchPool()
        }
        return dan
    }

    suspend fun fetchBare(
        r18Mode: Int,
        route: NetworkRoute = NetworkRoute.NORMAL,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
    ): String =
        hedgedFetch(
            acceptCandidate = acceptCandidate,
            primaryCall = { LoliconSearchClient.fetchBare(r18Mode, route, acceptCandidate) },
            secondaryCall = { DanbooruSearchClient.fetchBooruPool(emptyList(), emptyArray(), r18Mode, acceptCandidate) },
        )

    /** Primary fast-miss starts fallback immediately; a slow primary gets a bounded head start. */
    internal suspend fun hedgedFetch(
        hedgeDelayMs: Long = PROVIDER_HEDGE_DELAY_MS,
        acceptCandidate: (String) -> Boolean = { it.isNotEmpty() },
        primaryCall: suspend () -> String,
        secondaryCall: suspend () -> String,
    ): String =
        supervisorScope {
            val results = Channel<CandidateResult>(capacity = 2)
            val primaryWasAccepted = CompletableDeferred<Boolean>()
            suspend fun safeCall(call: suspend () -> String): CandidateResult =
                try {
                    val url = call()
                    CandidateResult(url, url.isNotEmpty() && acceptCandidate(url))
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    CandidateResult("", accepted = false)
                } catch (_: Exception) {
                    CandidateResult("", accepted = false)
                }

            val primary =
                launch {
                    val result = safeCall(primaryCall)
                    primaryWasAccepted.complete(result.accepted)
                    results.send(result)
                }
            val secondary =
                launch {
                    val acceptedBeforeDelay =
                        withTimeoutOrNull(hedgeDelayMs.coerceAtLeast(1L)) {
                            primaryWasAccepted.await()
                        }
                    if (acceptedBeforeDelay == true) return@launch
                    results.send(safeCall(secondaryCall))
                }
            try {
                repeat(2) {
                    val result = results.receive()
                    if (result.accepted) {
                        primary.cancel()
                        secondary.cancel()
                        return@supervisorScope result.url
                    }
                }
                ""
            } finally {
                primary.cancel()
                secondary.cancel()
                results.cancel()
            }
        }

    private const val PROVIDER_HEDGE_DELAY_MS = 550L
}
