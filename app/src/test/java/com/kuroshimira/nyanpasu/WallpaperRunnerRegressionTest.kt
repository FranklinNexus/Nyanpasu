package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.network.MissingArtworkWindow
import com.kuroshimira.nyanpasu.search.SetuSearchEngine.SearchResult
import com.kuroshimira.nyanpasu.wallpaper.*
import com.kuroshimira.nyanpasu.work.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch.Source
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.Config(sdk = [34])
@RunWith(RobolectricTestRunner::class)
class WallpaperRunnerRegressionTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = WallpaperPrefs.prefs(ctx)
    private val first = "https://pixiv.cat/100.jpg"
    private val mirror = "https://pixiv.cat/200.jpg"
    private fun raw(color: Int = Color.RED) = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun reset(home: Int, lock: Int) {
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_HOME_STATE, home).putInt(WallpaperPrefs.KEY_LOCK_STATE, lock).commit()
        WallpaperFiles.clearPrefetchBuffers(ctx)
        WallpaperFiles.homeFile(ctx).delete()
        WallpaperFiles.lockFile(ctx).delete()
    }

    @Test fun rejectedPrefetchCannotConsumeAnUnshownReservation() = runBlocking {
        reset(1, 0)
        suspend fun fill(slot: String, url: String) = WallpaperJobRunner.run(
            ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, false, slot, emptySet(), { raw() },
            search = { _, _, _ -> SearchResult(url, false) },
        )
        assertTrue(fill("a", first).ok)
        assertTrue(fill("b", mirror).retryRecommended)
        assertTrue(WallpaperPrefs.readRecentImageFingerprints(prefs).isEmpty())
        var shown = 0
        assertTrue(PreparedWallpaperApplier.tryApply(ctx, applyWallpaper = { _, _, _, _, _ ->
            shown++; WallpaperApplyResult(true, false)
        })?.ok == true)
        assertEquals(1, shown)
        assertFalse(WallpaperFiles.bufferFile(ctx, "b").exists())
    }

    @Test fun complementRejectsSamePixelsBeforeWritingLock() = runBlocking {
        reset(1, 2)
        val bitmap = ImageProcessor.centerCrop(ctx, raw(), recycleSource = true)
        try { WallpaperFiles.saveBitmapSafely(ctx, bitmap, WallpaperFiles.HOME) } finally { bitmap.recycle() }
        WallpaperPrefs.saveHomeSourceUrl(prefs, first)
        val outcome = WallpaperJobRunner.runLockComplement(ctx, 0, emptyArray(), emptyArray(), 1, 2, 0,
            interactive = true, downloadBitmap = { raw() }, search = { _, criteria, _ ->
                assertTrue(first in criteria.recentUrls)
                assertTrue(checkNotNull(criteria.confirmCandidate).invoke(mirror))
                SearchResult(mirror, false)
            })
        assertTrue(outcome.retryRecommended)
        assertFalse(WallpaperFiles.lockFile(ctx).exists())
    }

    @Test fun delayedPrefetchLeavesAnAlreadyFilledSlotForTheNextConsumer() = runBlocking {
        reset(1, 0)
        suspend fun fill(url: String, color: Int) = WallpaperJobRunner.run(
            ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, false, "a", emptySet(), { raw(color) },
            search = { _, _, _ -> SearchResult(url, false) },
        )
        assertTrue(fill(first, Color.RED).ok)
        val bytes = WallpaperFiles.bufferFile(ctx, "a").readBytes()
        assertTrue(fill(mirror, Color.BLUE).ok)
        assertEquals(first, WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
        assertArrayEquals(bytes, WallpaperFiles.bufferFile(ctx, "a").readBytes())
        assertTrue(WallpaperPrefs.readRecentImageFingerprints(prefs).isEmpty())
    }

    @Test fun mirroredLockIsReselectedWithoutRedownloadingHome() = runBlocking {
        reset(1, 2)
        val alternate = "https://pixiv.cat/300.jpg"
        val downloads = mutableListOf<String>()
        var applied = 0
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 2, 0, true, "a",
            emptySet(), { url ->
                synchronized(downloads) { downloads.add(url) }
                raw(if (url == alternate) Color.WHITE else Color.BLACK)
            }, search = { _, criteria, _ ->
                SearchResult(when {
                    mirror in criteria.recentUrls -> alternate
                    first in criteria.recentUrls -> mirror
                    else -> first
                }, false)
            }, apply = { _, _, _, _, lock ->
                assertNotNull(lock)
                applied++
                WallpaperApplyResult()
            })
        assertTrue("downloads=$downloads, outcome=$outcome", outcome.ok)
        assertEquals(1, applied)
        assertEquals(1, downloads.count { it == first })
        assertFalse(WallpaperPrefs.readRecentFetchedUrls(prefs).contains("pixiv:200"))
    }

    @Test fun refusedLockOnlyWriteLeavesPreviouslyDisplayedPreviewIntact() = runBlocking {
        reset(0, 1)
        val old = raw(Color.BLUE)
        try { WallpaperFiles.saveBitmapSafely(ctx, old, WallpaperFiles.LOCK) } finally { old.recycle() }
        val before = WallpaperFiles.lockFile(ctx).readBytes()
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 0, 1, 0, true, "a",
            emptySet(), { raw(Color.WHITE) }, search = { _, _, _ -> SearchResult(mirror, false) },
            apply = { _, _, _, _, _ -> WallpaperApplyResult(homeOk = true, lockOk = false) })
        assertFalse(outcome.ok)
        assertArrayEquals(before, WallpaperFiles.lockFile(ctx).readBytes())
        assertTrue(WallpaperPrefs.readRecentFetchedUrls(prefs).isEmpty())
    }

    @Test fun timedOutSearchRetriesButCompletedEmptySearchDoesNot() = runBlocking {
        reset(1, 0)
        for (timeout in listOf(false, true)) {
            val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
                emptySet(), { error("empty search must not start a download") },
                search = { _, _, _ -> SearchResult("", timeout) })
            assertEquals(timeout, WallpaperWorker.shouldRetryPeriodicTransfer(outcome, 0))
        }
    }

    @Test fun allMirrorsMissingSelectsAnotherWorkWithoutBurningDisplayHistory() = runBlocking {
        reset(1, 0)
        var time = 10L
        val unavailable = MissingArtworkWindow { time }
        val downloads = mutableListOf<String>()
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { url ->
                downloads.add(url)
                if (url == first) {
                    unavailable.record(first, listOf(404, 410, 404))
                    null
                } else raw()
            }, search = { _, criteria, _ ->
                SearchResult(if ("pixiv:100" in criteria.recentUrls) mirror else first, false)
            }, apply = { _, _, _, _, _ -> WallpaperApplyResult(true, false) }, missing = unavailable)
        assertTrue(outcome.ok)
        assertEquals(listOf(first, mirror), downloads)
        assertEquals(setOf("pixiv:200"), WallpaperPrefs.readRecentFetchedUrls(prefs))
        time += 31 * 60_000L
        assertTrue(unavailable.keys().isEmpty())
    }

    @Test fun timeoutOrServerErrorDoesNotBlacklistArtworkOrReselectInSameRun() = runBlocking {
        reset(1, 0)
        val unavailable = MissingArtworkWindow { 10L }
        var searches = 0
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { unavailable.record(it, listOf(404, null, 503)); null },
            search = { _, _, _ -> searches++; SearchResult(first, false) }, missing = unavailable)
        assertEquals(WallpaperFailureKind.DOWNLOAD, outcome.failureKind)
        assertTrue(unavailable.keys().isEmpty())
        assertEquals(1, searches)
        assertTrue(WallpaperPrefs.readRecentFetchedUrls(prefs).isEmpty())
    }

    @Test fun artworkDisplayedByAnotherTaskDuringDownloadIsReselectedBeforeSystemWrite() = runBlocking {
        reset(1, 0)
        val downloads = mutableListOf<String>()
        val applied = mutableListOf<Int>()
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { url ->
                downloads.add(url)
                // Model a second task committing the same artwork under a different mirror.
                if (url == first) WallpaperPrefs.appendRecentFetchedUrl(prefs, "https://pixiv.re/100.png")
                raw(if (url == first) Color.BLACK else Color.WHITE)
            }, search = { _, criteria, _ ->
                SearchResult(if ("pixiv:100" in criteria.recentUrls) mirror else first, false)
            }, apply = { _, bitmap, _, _, _ ->
                applied.add(bitmap.getPixel(0, 0))
                WallpaperApplyResult(true, false)
            }, missing = MissingArtworkWindow { 0 })
        assertTrue(outcome.ok)
        assertEquals(listOf(first, mirror), downloads)
        assertEquals(listOf(Color.WHITE), applied)
    }

    @Test fun samePixelsUnderDifferentIdSelectsDifferentPictureBeforeSystemWrite() = runBlocking {
        reset(1, 0)
        val existing = raw(Color.BLACK)
        WallpaperFiles.saveBitmapSafely(ctx, existing, WallpaperFiles.HOME)
        existing.recycle()
        var applies = 0
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { raw(if (it == first) Color.BLACK else Color.WHITE) },
            search = { _, criteria, _ -> SearchResult(if ("pixiv:100" in criteria.recentUrls) mirror else first, false) },
            apply = { _, _, _, _, _ -> applies++; WallpaperApplyResult(true, false) }, missing = MissingArtworkWindow { 0 })
        assertTrue(outcome.ok)
        assertEquals(1, applies)
        assertEquals(setOf("pixiv:200"), WallpaperPrefs.readRecentFetchedUrls(prefs))
    }

    @Test fun failedInteractiveCdnReselectsOnceAndPreviewIsNeverMarkedDisplayed() = runBlocking {
        reset(1, 0)
        val available = "https://w.wallhaven.cc/full/ab/wallhaven-ab1234.jpg"
        val events = mutableListOf<String>()
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { url ->
                events.add("get:$url")
                if (url == first) null else raw()
            }, search = { _, criteria, _ ->
                assertTrue(criteria.interactive)
                SearchResult(if ("pixiv.cat" in criteria.excludedDownloadHosts) available else first, false)
            }, apply = { _, _, _, _, _ -> events.add("apply"); WallpaperApplyResult(true, false) },
            interactive = true, onCandidate = { events.add("preview:$it") }, missing = MissingArtworkWindow { 0 })
        assertTrue(outcome.ok)
        assertEquals(listOf("preview:$first", "get:$first", "preview:", "preview:$available", "get:$available", "apply"), events)
        assertEquals(setOf("wallhaven:ab1234"), WallpaperPrefs.readRecentFetchedUrls(prefs))
    }

    @Test fun rapidMetadataOnStalledCdnLosesToDecodedIndependentWallpaper() = runBlocking {
        reset(1, 0)
        val actual = "https://safebooru.org/images/1/b.jpg"
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val preview = mutableListOf<String>()
        val downloads = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val outcome = WallpaperJobRunner.run(ctx, 50, arrayOf("blue_hair"), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { url ->
                downloads.add(url)
                if (url == first) try { started.complete(Unit); awaitCancellation() } finally { cancelled.complete(Unit) }
                else raw()
            }, search = { _, criteria, mode ->
                assertArrayEquals(arrayOf("blue_hair"), criteria.strictTags)
                assertEquals(0, mode)
                val confirm = checkNotNull(criteria.confirmCandidate)
                SearchResult(InteractiveSourceSearch.race(listOf(Source.LOLICON, Source.GELBOORU), { it.isNotEmpty() }, 5) { source ->
                    val url = if (source == Source.LOLICON) first else { started.await(); actual }
                    url.takeIf { confirm(it) }.orEmpty()
                }, false)
            }, apply = { _, _, _, _, _ -> WallpaperApplyResult(true, false) }, interactive = true,
            onCandidate = { preview.add(it) }, missing = MissingArtworkWindow { 0 })
        assertTrue(outcome.ok)
        assertTrue(cancelled.isCompleted)
        assertEquals(listOf(first, actual), downloads.toList())
        assertEquals(listOf(first, actual), preview)
        assertEquals(setOf("url:$actual"), WallpaperPrefs.readRecentFetchedUrls(prefs))
    }

    @Test fun firstMetadataTimeoutStillHasAFreshSearchAndTransferBudget() = runBlocking {
        reset(1, 0)
        var calls = 0
        val outcome = WallpaperJobRunner.run(ctx, 50, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { raw() }, search = { _, _, _ ->
                if (calls++ == 0) SearchResult("", timedOut = true) else SearchResult(first, false)
            }, apply = { _, _, _, _, _ -> WallpaperApplyResult(true, false) }, interactive = true)
        assertTrue(outcome.ok)
        assertEquals(2, calls)
    }

    @Test fun failedLockTransferReselectsOnlyTheLockAndNeverDownloadsTheHomeAgain() = runBlocking {
        reset(1, 2)
        val goodLock = "https://safebooru.org/images/1/lock.jpg"
        val badLock = "https://w.wallhaven.cc/full/ab/wallhaven-ab1234.jpg"
        val downloads = mutableListOf<String>()
        val outcome = WallpaperJobRunner.run(ctx, 50, emptyArray(), emptyArray(), 1, 2, 0, true, "a",
            emptySet(), { url ->
                downloads.add(url)
                when (url) { first -> raw(Color.BLACK); goodLock -> raw(Color.WHITE); else -> null }
            }, search = { _, criteria, _ ->
                SearchResult(when {
                    "w.wallhaven.cc" in criteria.excludedDownloadHosts -> goodLock
                    first in criteria.recentUrls -> badLock
                    else -> first
                }, false)
            }, apply = { _, _, _, _, lock -> assertNotNull(lock); WallpaperApplyResult(true, true) },
            interactive = true, missing = MissingArtworkWindow { 0 })
        assertTrue(outcome.ok)
        assertEquals(listOf(first, badLock, goodLock), downloads)
        assertEquals(setOf("url:$goodLock", "pixiv:100"), WallpaperPrefs.readRecentFetchedUrls(prefs))
    }

    @Test fun losingConnectivityDuringManualDownloadDoesNotSpinOrApplyPreview() = runBlocking {
        reset(1, 0)
        var searches = 0
        val outcome = WallpaperJobRunner.run(ctx, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a",
            emptySet(), { null }, search = { _, _, _ -> searches++; SearchResult(first, false) },
            apply = { _, _, _, _, _ -> error("preview is not a wallpaper") },
            interactive = true, canReselect = { false }, missing = MissingArtworkWindow { 0 })
        assertFalse(outcome.ok)
        assertEquals(1, searches)
        assertTrue(WallpaperPrefs.readRecentFetchedUrls(prefs).isEmpty())
    }

    @Test fun offlineReserveCannotReturnShownArtOrOverrideRequiredTags() = runBlocking {
        val offline = com.kuroshimira.nyanpasu.network.NetworkRoute.OFFLINE
        val used = mutableSetOf<String>()
        val criteria = com.kuroshimira.nyanpasu.search.SetuSearchEngine.Context(50, emptyArray(), emptyArray(),
            interactive = true, confirmCandidate = { true })
        while (true) {
            val result = InteractiveSourceSearch.find(criteria.copy(recentUrls = used), 0, offline)
            assertFalse(result.timedOut)
            if (result.url.isEmpty()) break
            assertNotNull(com.kuroshimira.nyanpasu.search.PepperCarrotSource.bundledAsset(result.url))
            assertTrue(used.add(com.kuroshimira.nyanpasu.network.WallpaperImageIdentity.dedupeKey(result.url)))
        }
        assertTrue(used.size >= 2)
        assertEquals("", InteractiveSourceSearch.find(criteria.copy(strictTags = arrayOf("blue_hair")), 0, offline).url)
        assertEquals("", InteractiveSourceSearch.find(criteria, 2, offline).url)
    }
}
