package com.kuroshimira.nyanpasu.search

import com.kuroshimira.nyanpasu.network.ApiCallBudget
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.network.ImageUrlFallback
import com.kuroshimira.nyanpasu.network.NetworkRoute
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Foreground search: race independent image hosts, retaining required tags, style and rating. */
internal object InteractiveSourceSearch {
    internal enum class Source { LOLICON, DANBOORU, WALLHAVEN, GELBOORU, BOORU_POOL }

    internal class Hosts(excluded: Set<String>) {
        private val excluded = excluded.mapTo(mutableSetOf()) { group(it) }
        fun blocks(host: String): Boolean = group(host) in excluded
        fun allowsUrl(url: String): Boolean = excluded.isEmpty() || !blocks(AppHttpClient.requestHost(url))

        private fun group(host: String): String = host.trim().lowercase().let {
            if (ImageUrlFallback.isPixivDownloadHost(it)) "i.pximg.net" else it
        }
    }

    internal fun sources(tags: Array<String>, style: Int, mode: Int, hosts: Hosts): List<Source> = buildList {
        // Gel and Moe have independent listings and image hosts. Never wait for Moe to exhaust its calls first.
        if (mode == 0 && !hosts.blocks("safebooru.org")) add(Source.GELBOORU)
        if (!hosts.blocks("i.pximg.net")) add(Source.LOLICON)
        // Wallhaven returns SFW anime portraits but has no reliable mapping for the slider or user tags.
        if (mode == 0 && tags.isEmpty() && SearchScoring.styleBand(style) == SearchScoring.StyleBand.NEUTRAL &&
            !hosts.blocks("w.wallhaven.cc")
        ) add(Source.WALLHAVEN)
        if (!hosts.blocks("cdn.donmai.us")) add(Source.DANBOORU)
        if (mode != 0) add(Source.GELBOORU)
        add(Source.BOORU_POOL)
    }.let { eligible ->
        EndpointHealthTracker.preferImageHosts(eligible) { source -> when (source) {
            Source.GELBOORU -> listOf("safebooru.org", "tbib.org", "img.xbooru.com")
            Source.LOLICON -> listOf("i.pximg.net", "i.pixiv.re", "i.pixiv.nl", "pixiv.cat")
            Source.DANBOORU -> listOf("cdn.donmai.us")
            Source.WALLHAVEN -> listOf("w.wallhaven.cc")
            Source.BOORU_POOL -> listOf("files.yande.re", "assets.yande.re", "konachan.net", "konachan.com")
        } }
    }

    internal fun allowPortraitBackup(ctx: SetuSearchEngine.Context, mode: Int, hosts: Hosts): Boolean =
        mode == 0 && ctx.strictTags.isEmpty() &&
            SearchScoring.styleBand(ctx.styleValue) != SearchScoring.StyleBand.NEUTRAL && !hosts.blocks("w.wallhaven.cc")

    internal fun permitsPortraitReserve(mode: Int, strictTags: Array<String>) = mode == 0 && strictTags.isEmpty()

    suspend fun find(ctx: SetuSearchEngine.Context, mode: Int, route: NetworkRoute): SetuSearchEngine.SearchResult {
        val window = if (ctx.confirmCandidate == null) SEARCH_MS else VERIFIED_SEARCH_MS
        val deadline = SearchTierBudget(window)
        val hosts = Hosts(ctx.excludedDownloadHosts)
        val acceptIdentity: (String) -> Boolean = { SetuSearchEngine.accept(it, ctx.recentUrls) }
        val acceptFile: (String) -> Boolean = { hosts.allowsUrl(it) && acceptIdentity(it) }
        val apiTimeout = AtomicBoolean()
        val matchingTransfers = AtomicInteger()
        val allowReserve = permitsPortraitReserve(mode, ctx.strictTags)
        // This candidate has a local rendition. Prior failure of its public host is irrelevant.
        suspend fun bundled(): String {
            val url = PepperCarrotSource.fetchBundled(acceptIdentity)
            return url.takeIf { it.isNotEmpty() && ctx.confirmCandidate?.invoke(it) != false }.orEmpty()
        }
        if (route == NetworkRoute.OFFLINE) return SetuSearchEngine.SearchResult(if (allowReserve) bundled() else "", false)
        suspend fun verified(url: String): String =
            url.takeIf { it.isNotEmpty() && acceptFile(it) && ctx.confirmCandidate?.invoke(it) != false }.orEmpty()
        suspend fun verifyMatch(url: String): String {
            if (url.isEmpty() || ctx.confirmCandidate == null) return verified(url)
            matchingTransfers.incrementAndGet()
            return try { verified(url) } finally { matchingTransfers.decrementAndGet() }
        }

        suspend fun stage(tags: Array<String>, callsPerSource: Int): String {
            val variants = TagExpander.expand(tags).distinct().take(3)
            val useStyle = !TagExpander.isConflictWithSlider(tags)
            return race(sources(tags, ctx.styleValue, mode, hosts), acceptFile) { source ->
                // Each provider has a reserved listing. A fast sequence of empty/error pages on
                // one API cannot consume the request that would start an independent image CDN.
                val budget = ApiCallBudget(if (source == Source.WALLHAVEN) maxOf(2, callsPerSource) else callsPerSource, callTimeoutMs = 4_800L)
                try {
                    withContext(budget) {
                        for (variant in variants) {
                            val url = SetuFetchPipeline.fetchInteractive(
                                source, variant, tags, ctx.styleValue, useStyle, mode, route, acceptFile, acceptIdentity,
                            )
                            val accepted = verifyMatch(url)
                            if (accepted.isNotEmpty()) return@withContext accepted
                        }
                        ""
                    }
                } finally {
                    if (budget.timedOut) apiTimeout.set(true)
                }
            }
        }

        val portraitBudget = ApiCallBudget(maxCalls = 2, callTimeoutMs = 5_200L)
        suspend fun matching(): String = withPortraitBackup(allowPortraitBackup(ctx, mode, hosts), matching = {
                if (ctx.strictTags.isEmpty() && ctx.softTags.isNotEmpty()) {
                    // Keep a preferred download alive while looking for a fallback.
                    SetuFetchPipeline.hedgedFetch(PREFERRED_MS,
                        primaryCall = { stage(ctx.softTags, 1) }, secondaryCall = { stage(ctx.strictTags, 2) })
                } else stage(ctx.strictTags, 2)
            }, portrait = {
                withContext(portraitBudget) {
                    verifyMatch(WallhavenSearchClient.fetch(acceptFile))
                }
            })
        val url = deadline.run(window) {
            withArtReserve(allowReserve, ::matching, gallery = {
                val url = PepperCarrotSource.fetch { candidate ->
                    PepperCarrotSource.bundledAsset(candidate) == null && acceptFile(candidate)
                }
                verified(url)
            }, bundled = ::bundled, hasMatchingTransfer = { matchingTransfers.get() > 0 })
        }.orEmpty()
        return SetuSearchEngine.SearchResult(url, url.isEmpty() && (deadline.didTimeOut() || apiTimeout.get() || portraitBudget.timedOut))
    }

    /** Reserve a slot for actual local bytes even when every provider's listing or image stalls.
     * Give a live matching transfer more time than an API that has not found anything. */
    internal suspend fun withArtReserve(
        eligible: Boolean, matching: suspend () -> String, gallery: suspend () -> String, bundled: suspend () -> String,
        hasMatchingTransfer: () -> Boolean, onlineHeadStartMs: Long = 4_500L,
        galleryHeadStartMs: Long = 2_000L, transferGraceMs: Long = 7_000L,
    ): String = if (!eligible) matching() else SetuFetchPipeline.hedgedFetch(
        hedgeDelayMs = onlineHeadStartMs, primaryCall = matching, secondaryCall = {
            SetuFetchPipeline.hedgedFetch(hedgeDelayMs = galleryHeadStartMs, primaryCall = gallery, secondaryCall = {
                if (hasMatchingTransfer()) delay(transferGraceMs)
                bundled()
            })
        },
    )

    /** The UI describes the PURE portrait fallback. Keep style first and reserve time for the independent CDN. */
    internal suspend fun withPortraitBackup(
        eligible: Boolean,
        matching: suspend () -> String,
        portrait: suspend () -> String,
        headStartMs: Long = STYLE_HEAD_START_MS,
    ): String = if (!eligible) matching() else SetuFetchPipeline.hedgedFetch(
        hedgeDelayMs = headStartMs, primaryCall = matching, secondaryCall = portrait,
    )

    /** Only start the next source on a miss or after a short head start. A hit cancels all losers. */
    internal suspend fun race(
        sources: List<Source>,
        accept: (String) -> Boolean,
        hedgeMs: Long = 220L,
        fetch: suspend (Source) -> String,
    ): String {
        suspend fun remaining(i: Int): String {
            if (i >= sources.size) return ""
            if (i == sources.lastIndex) return fetch(sources[i]).takeIf(accept).orEmpty()
            return SetuFetchPipeline.hedgedFetch(
                hedgeDelayMs = hedgeMs, acceptCandidate = accept,
                primaryCall = { fetch(sources[i]) }, secondaryCall = { remaining(i + 1) },
            )
        }
        return remaining(0)
    }

    internal const val SEARCH_MS = 9_000L
    private const val VERIFIED_SEARCH_MS = 23_000L
    private const val PREFERRED_MS = 2_400L
    private const val STYLE_HEAD_START_MS = 3_600L
}
