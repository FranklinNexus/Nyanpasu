package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.ApiCallBudget
import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch.Hosts
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch.Source
import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InteractiveSourceSearchTest {
    @Test fun stalledListingsRaceAndCancelWhenAnIndependentDownloadHostWins() = runBlocking {
        val hosts = Hosts(setOf("I.PIXIV.RE"))
        assertFalse(hosts.allowsUrl("https://pixiv.cat/200.jpg"))
        assertFalse(hosts.allowsUrl("https://i.pximg.net/img-original/work.jpg"))
        assertTrue(hosts.allowsUrl("https://cdn.donmai.us/original/work.jpg"))
        val sources = InteractiveSourceSearch.sources(emptyArray(), 50, 0, hosts)
        val cancelled = CompletableDeferred<Unit>()
        val url = InteractiveSourceSearch.race(sources, hosts::allowsUrl, hedgeMs = 5L) {
            when (it) {
                Source.LOLICON -> error("the failed CDN must not win via another alias")
                Source.WALLHAVEN -> try { awaitCancellation() } finally { cancelled.complete(Unit) }
                Source.DANBOORU -> "https://cdn.donmai.us/original/work.jpg"
                Source.GELBOORU, Source.BOORU_POOL -> ""
            }
        }
        assertEquals("https://cdn.donmai.us/original/work.jpg", url)
        assertTrue(cancelled.isCompleted)
        assertTrue(Hosts(emptySet()).allowsUrl("https://i.pixiv.re/another.jpg"))
    }

    @Test fun extremeSliderKeepsStyleFirstAndCanRecoverThroughPurePortraitsOnly() = runBlocking {
        val hosts = Hosts(setOf("i.pximg.net", "cdn.donmai.us"))
        val ctx = SetuSearchEngine.Context(0, emptyArray(), arrayOf("blue_hair"), interactive = true)
        for (style in listOf(0, 100)) {
            val allowed = InteractiveSourceSearch.allowPortraitBackup(ctx.copy(styleValue = style), 0, hosts)
            assertTrue(allowed)
            assertEquals(listOf(Source.GELBOORU, Source.BOORU_POOL), InteractiveSourceSearch.sources(emptyArray(), style, 0, hosts))
            assertEquals("matched style", InteractiveSourceSearch.withPortraitBackup(allowed,
                matching = { "matched style" }, portrait = { error("premature fallback") }))
            assertEquals("pure portrait", InteractiveSourceSearch.withPortraitBackup(allowed,
                matching = { awaitCancellation() }, portrait = { "pure portrait" }, headStartMs = 5L))
        }
        assertFalse(InteractiveSourceSearch.allowPortraitBackup(ctx.copy(strictTags = arrayOf("blue_hair")), 0, hosts))
        for (mode in listOf(1, 2)) assertFalse(InteractiveSourceSearch.allowPortraitBackup(ctx, mode, hosts))
        assertFalse(InteractiveSourceSearch.allowPortraitBackup(ctx, 0, Hosts(setOf("w.wallhaven.cc"))))
        assertFalse(Source.WALLHAVEN in InteractiveSourceSearch.sources(arrayOf("blue_hair"), 50, 0, hosts))
        assertFalse(Source.WALLHAVEN in InteractiveSourceSearch.sources(emptyArray(), 50, 1, hosts))
    }

    @Test fun realDownloadsOrderProvidersEvenWhenSameHostListsSuccessfully() {
        EndpointHealthTracker.resetForTests()
        try {
            val eligible = { InteractiveSourceSearch.sources(emptyArray(), 50, 0, Hosts(emptySet())) }
            assertEquals(Source.GELBOORU, eligible().first())
            repeat(3) { EndpointHealthTracker.record("https://safebooru.org/images/file.jpg", false, 500) }
            repeat(5) { EndpointHealthTracker.recordListing("https://safebooru.org/index.php", true, 20) }
            EndpointHealthTracker.record("https://cdn.donmai.us/original/file.jpg", true, 600)
            assertEquals(Source.DANBOORU, eligible().first())
            assertEquals(Source.GELBOORU, eligible().last())
            EndpointHealthTracker.switchSession("a different network")
            assertEquals(Source.GELBOORU, eligible().first())
        } finally { EndpointHealthTracker.resetForTests() }
    }

    @Test fun eligiblePackagedPixelsHaveAnIndependentSlotWhenBothRemoteSourcesStall() = runBlocking {
        val primaryStopped = CompletableDeferred<Unit>()
        val onlineStopped = CompletableDeferred<Unit>()
        val winner = InteractiveSourceSearch.withArtReserve(true,
            matching = { try { awaitCancellation() } finally { primaryStopped.complete(Unit) } },
            gallery = { try { awaitCancellation() } finally { onlineStopped.complete(Unit) } },
            bundled = { "decoded packaged image" }, hasMatchingTransfer = { true },
            onlineHeadStartMs = 10, galleryHeadStartMs = 10, transferGraceMs = 10)
        assertEquals("decoded packaged image", winner)
        assertTrue(primaryStopped.isCompleted && onlineStopped.isCompleted)
        for ((mode, tags) in listOf(0 to arrayOf("cat"), 1 to emptyArray(), 2 to emptyArray())) {
            val eligible = InteractiveSourceSearch.permitsPortraitReserve(mode, tags)
            assertFalse(eligible)
            assertEquals("", InteractiveSourceSearch.withArtReserve(eligible, matching = { "" },
                gallery = { error("wrong intent") }, bundled = { error("wrong intent") }, hasMatchingTransfer = { false }))
        }
    }

    @Test fun failedListingsAreBoundedPerHostAndInTotalAndSlowCallsAreCancelled() = runBlocking {
        val budget = ApiCallBudget(maxCalls = 3, maxPerHost = 2, callTimeoutMs = 10L)
        var calls = 0
        repeat(5) { budget.request("a") { calls++; null } }
        assertEquals(2, calls)
        var cancelled = false
        assertNull(budget.request("b") { try { awaitCancellation() } finally { cancelled = true } })
        assertTrue(cancelled)
        assertTrue(budget.timedOut)
        assertNull(budget.request("c") { error("total limit exceeded") })
    }
}
