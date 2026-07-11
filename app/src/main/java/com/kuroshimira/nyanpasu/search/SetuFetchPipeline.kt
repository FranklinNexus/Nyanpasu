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
    ): String =
        hedgedFetch(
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
                    )
            },
            secondaryCall = {
                fetchSecondary(primaryTags, softTags, styleValue, r18Mode, useSlider, sliderRelaxed, intentSourceTags)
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
    ): String {
        val tagged = primaryTags.isNotEmpty()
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
            )
        if (dan.isEmpty() && tagged) {
            dan = DanbooruSearchClient.fetchBooruPool(primaryTags, intentSourceTags, r18Mode)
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
                )
        }
        if (dan.isEmpty() && !triedBooruPool) {
            dan = DanbooruSearchClient.fetchBooruPool(primaryTags, intentSourceTags, r18Mode)
        }
        return dan
    }

    suspend fun fetchBare(r18Mode: Int, route: NetworkRoute = NetworkRoute.NORMAL): String =
        hedgedFetch(
            primaryCall = { LoliconSearchClient.fetchBare(r18Mode, route) },
            secondaryCall = { DanbooruSearchClient.fetchBooruPool(emptyList(), emptyArray(), r18Mode) },
        )

    /** Primary fast-miss starts fallback immediately; a slow primary gets a bounded head start. */
    internal suspend fun hedgedFetch(
        hedgeDelayMs: Long = PROVIDER_HEDGE_DELAY_MS,
        primaryCall: suspend () -> String,
        secondaryCall: suspend () -> String,
    ): String =
        supervisorScope {
            val results = Channel<String>(capacity = 2)
            val primaryWasEmpty = CompletableDeferred<Boolean>()
            suspend fun safeCall(call: suspend () -> String): String =
                try {
                    call()
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    ""
                } catch (_: Exception) {
                    ""
                }

            val primary =
                launch {
                    val result = safeCall(primaryCall)
                    primaryWasEmpty.complete(result.isEmpty())
                    results.send(result)
                }
            val secondary =
                launch {
                    val emptyBeforeDelay =
                        withTimeoutOrNull(hedgeDelayMs.coerceAtLeast(1L)) {
                            primaryWasEmpty.await()
                        }
                    if (emptyBeforeDelay == false) return@launch
                    results.send(safeCall(secondaryCall))
                }
            try {
                repeat(2) {
                    val result = results.receive()
                    if (result.isNotEmpty()) {
                        primary.cancel()
                        secondary.cancel()
                        return@supervisorScope result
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
