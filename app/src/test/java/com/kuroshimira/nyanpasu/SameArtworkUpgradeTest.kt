package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.search.SetuSearchEngine.SearchResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.PreparedWallpaperApplier
import com.kuroshimira.nyanpasu.ui.PreparedPreview
import com.kuroshimira.nyanpasu.work.SameArtworkUpgrade
import com.kuroshimira.nyanpasu.work.WallpaperJobRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SameArtworkUpgradeTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = WallpaperPrefs.prefs(ctx)
    private val home = "https://safebooru.org/images/100/home.png"
    private val lock = "https://safebooru.org/images/100/lock.png"
    private fun spec(url: String) = WallpaperRenditions.Upgrade(url, 600, 1080)
    private fun bitmap(color: Int, w: Int = 600, h: Int = 1080) =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Before fun reset() {
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_HOME_STATE, 1).putInt(WallpaperPrefs.KEY_LOCK_STATE, 2)
            .putInt(WallpaperPrefs.KEY_R18_MODE, 1).commit()
        WallpaperFiles.clearPrefetchBuffers(ctx)
        WallpaperFiles.homeFile(ctx).delete()
        WallpaperFiles.lockFile(ctx).delete()
    }

    private suspend fun fill(slot: String, source: String, color: Int) {
        val outcome = WallpaperJobRunner.run(ctx, WallpaperPrefs.DEFAULT_STYLE, emptyArray(), emptyArray(), 1, 2, 1,
            false, slot, emptySet(), { bitmap(color) }, search = { _, _, _ -> SearchResult(source, false) },
            upgradeFor = { url -> spec(url) }, fetchOriginal = { error("prefetch should stop at the usable sample") })
        assertTrue(outcome.ok)
        assertEquals(source, WallpaperPrefs.readBufferSourceUrl(prefs, slot))
        assertEquals(spec(source), WallpaperPrefs.readBufferUpgrade(prefs, slot))
    }

    @Test fun localPreviewUsesThePreparedHomeWhileTheOriginalIsUnavailableAndDoesNotConsumeEitherSlot() = runBlocking {
        fill("a", home, Color.RED)
        val settings = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        val generation = WallpaperPrefs.readManualRefreshGeneration(prefs)
        assertNull(PreparedPreview.load(ctx, settings, generation))
        fill("b", lock, Color.WHITE)
        val preview = checkNotNull(PreparedPreview.load(ctx, settings, generation))
        try { assertEquals(Color.RED, preview.getPixel(0, 0)) } finally { preview.recycle() }
        assertFalse(WallpaperFiles.hasHomeWallpaper(ctx))
        assertEquals(lock, WallpaperPrefs.readBufferSourceUrl(prefs, "b"))
        assertNull(PreparedPreview.load(ctx, "other settings", generation))
        assertNull(PreparedPreview.load(ctx, settings, generation + 1))
        WallpaperPrefs.appendRecentImageFingerprint(prefs, checkNotNull(WallpaperPrefs.readBufferImageFingerprint(prefs, "b")))
        assertNull(PreparedPreview.load(ctx, settings, generation))
    }

    @Test fun preparedPairUpgradesOneOriginalAndKeepsOtherSampleInSingleWrite() = runBlocking {
        fill("a", home, Color.RED)
        fill("b", lock, Color.WHITE)
        // Keep the composition and colours identical. A tiny centre detail only present
        // in the HD rendition lets us distinguish the applied and persisted pixels.
        val hdColor = Color.YELLOW
        val lockStarted = CompletableDeferred<Unit>()
        var writes = 0
        val outcome = PreparedWallpaperApplier.tryApply(ctx, applyWallpaper = { _, h, _, _, l ->
            writes++
            assertEquals(hdColor, h.getPixel(h.width / 2, h.height / 2))
            assertEquals(Color.RED, h.getPixel(0, 0))
            assertEquals(Color.WHITE, checkNotNull(l).getPixel(0, 0))
            WallpaperApplyResult(true, true)
        }, fetchOriginal = { url -> when (url) {
            home -> {
                lockStarted.await()
                bitmap(Color.RED, 800, 1440).apply {
                    for (x in width / 2 - 3..width / 2 + 3)
                        for (y in height / 2 - 3..height / 2 + 3) setPixel(x, y, hdColor)
                }
            }
            lock -> { lockStarted.complete(Unit); null }
            else -> error("not the selected artwork")
        } })
        assertTrue(outcome?.ok == true)
        assertEquals(1, writes)
        val saved = BitmapFactory.decodeFile(WallpaperFiles.homeFile(ctx).path)
        try { assertEquals(hdColor, saved.getPixel(saved.width / 2, saved.height / 2)) } finally { saved.recycle() }
        assertEquals(home, WallpaperPrefs.readHomeSourceUrl(prefs))
        assertNull(WallpaperPrefs.readBufferUpgrade(prefs, "a"))
    }

    @Test fun hdThatMatchesEarlierHistoryIsRejectedEvenWhenMediumPassed() = runBlocking {
        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 0).commit()
        fun illustration(level: Int, width: Int, height: Int): Bitmap {
            val pixels = IntArray(width * height) { idx ->
                val x = (idx % width) * 8 / width
                val y = (idx / width) * 12 / height
                val v = level + ((x * 7 + y * 3 + x * y) % 37)
                Color.rgb(v, v, v)
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }
        fun hashOf(level: Int, width: Int, height: Int): com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint {
            val bmp = com.kuroshimira.nyanpasu.wallpaper.ImageProcessor.centerCrop(ctx, illustration(level,width,height), true)
            return try { com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint.fromBitmap(bmp) } finally { bmp.recycle() }
        }
        val medium = hashOf(80, 600, 1080)
        val original = hashOf(94, 800, 1440)
        val earlier = original.copy(meanLuminance = original.meanLuminance + 22)
        assertTrue("same composition must qualify for HD", medium.isNear(original))
        assertFalse("pre-upgrade check alone would allow the sample", medium.isNear(earlier))
        assertTrue("final image must be rejected", original.isNear(earlier))
        val out = WallpaperJobRunner.run(ctx, WallpaperPrefs.DEFAULT_STYLE, emptyArray(), emptyArray(), 1, 0, 1,
            false, "a", emptySet(), { illustration(80,600,1080) }, search = { _,_,_ -> SearchResult(home,false) },
            upgradeFor = { spec(it) })
        assertTrue(out.ok)
        WallpaperPrefs.appendRecentImageFingerprint(prefs, earlier)
        var writes = 0
        val result = PreparedWallpaperApplier.tryApply(ctx, applyWallpaper = { _,_,_,_,_ ->
            writes++; WallpaperApplyResult(true,false)
        }, fetchOriginal = { illustration(94,800,1440) })
        assertEquals(0, writes)
        assertNull(result)
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs,"a"))
    }

    @Test fun supersededGenerationWhileOriginalLoadsLeavesBothSlotsAndNeverApplies() = runBlocking {
        fill("a", home, Color.RED)
        fill("b", lock, Color.WHITE)
        var valid = true
        val outcome = PreparedWallpaperApplier.tryApply(ctx, applyWallpaper = { _, _, _, _, _ -> error("stale settings") },
            fetchOriginal = { valid = false; null }, canConsume = { valid })
        assertNull(outcome)
        assertTrue(WallpaperFiles.bufferFile(ctx, "a").exists() && WallpaperFiles.bufferFile(ctx, "b").exists())
        assertFalse(WallpaperFiles.homeFile(ctx).exists())
    }

    @Test fun bothHdRequestsShareOneDeadlineAndStalledSiblingCannotLoseCompletedPixels() = runBlocking {
        val released = CompletableDeferred<Unit>()
        val stalled = CompletableDeferred<Unit>()
        val result = SameArtworkUpgrade.collect(ctx, listOf(SameArtworkUpgrade.Request(home, spec(home), "home"),
            SameArtworkUpgrade.Request(lock, spec(lock), "lock")), "network", { url ->
            if (url == home) { stalled.await(); bitmap(Color.RED, 700, 1260) }
            else try { stalled.complete(Unit); awaitCancellation() } finally { released.complete(Unit) }
        }, budgetMs = 550)
        assertEquals(setOf(home), result.keys)
        kotlinx.coroutines.withTimeout(2_000) { released.await() }
        result.values.forEach(Bitmap::recycle)
    }

    @Test fun decodedAndApprovedCandidateSurvivesListingTimeoutBoundary() = runBlocking {
        val outcome = WallpaperJobRunner.run(ctx, 50, arrayOf("scenery"), emptyArray(), 1, 0, 1, true, "a",
            emptySet(), { bitmap(Color.BLACK) }, interactive = true, search = { _, criteria, _ ->
                assertTrue(checkNotNull(criteria.confirmCandidate).invoke(home))
                SearchResult("", timedOut = true)
            }, apply = { _, _, _, _, _ -> WallpaperApplyResult(true, false) })
        assertTrue(outcome.ok)
        assertEquals(home, WallpaperPrefs.readHomeSourceUrl(prefs))
    }
}
