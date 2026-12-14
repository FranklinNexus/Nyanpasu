package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.search.SetuSearchEngine.SearchResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.SameArtworkUpgrade
import com.kuroshimira.nyanpasu.work.WallpaperJobRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
class LockUpgradeRoutingTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val prefs get() = WallpaperPrefs.prefs(ctx)
    private val homeUrl = "https://pixiv.cat/3001.jpg"
    private val oldUrl = "https://pixiv.cat/3002.jpg"
    private val newUrl = "https://safebooru.org/images/3003.png"
    private fun image(color: Int, w: Int = 600, h: Int = 1080) =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun original() = image(Color.RED, 800, 1440).apply {
        for (x in 397..403) for (y in 717..723) setPixel(x, y, Color.YELLOW)
    }
    private fun spec(url: String) = if (url == newUrl) WallpaperRenditions.Upgrade(newUrl, 600, 1080) else null

    @Before fun reset() {
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_HOME_STATE, 1).putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        WallpaperFiles.clearPrefetchBuffers(ctx)
        WallpaperFiles.homeFile(ctx).delete()
        WallpaperFiles.lockFile(ctx).delete()
    }

    @Test fun stalledPreferredOriginalStillLetsSecondMirrorDecodeAndCancelsTheFirst() = runBlocking {
        val cancelled = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val expected = image(Color.BLACK, 16, 16)
        val actual = withTimeout(1_000) { SameArtworkUpgrade.raceOriginals(listOf("slow", "works"), 5) { route ->
            if (route == "slow") try { started.complete(Unit); awaitCancellation() } finally { cancelled.complete(Unit) }
            else { started.await(); expected }
        } }
        assertSame(expected, actual)
        withTimeout(1_000) { cancelled.await() }
        actual!!.recycle()
    }

    @Test fun replacementLockUsesItsOwnOriginalWithoutRedownloadingHome() = runBlocking {
        var homes = 0
        var upgraded = 0
        val outcome = WallpaperJobRunner.run(ctx, 50, emptyArray(), emptyArray(), 1, 2, 0, true, "a", emptySet(),
            downloadBitmap = { url ->
                if (url == homeUrl) homes++
                image(if (url == newUrl) Color.RED else Color.BLACK)
            }, search = { _, criteria, _ ->
                SearchResult(when { oldUrl in criteria.recentUrls -> newUrl; homeUrl in criteria.recentUrls -> oldUrl; else -> homeUrl }, false)
            }, upgradeFor = ::spec, fetchOriginal = { assertEquals(newUrl, it); upgraded++; original() },
            apply = { _, _, _, _, l ->
                val lock = requireNotNull(l)
                assertEquals(Color.YELLOW, lock.getPixel(lock.width/2, lock.height/2))
                WallpaperApplyResult(true, true)
            })
        assertTrue(outcome.ok)
        assertEquals(1, homes)
        assertEquals(1, upgraded)
    }

    private fun saveHome() {
        val raw = image(Color.BLACK)
        try { WallpaperFiles.saveBitmapSafely(ctx, raw, WallpaperFiles.HOME) } finally { raw.recycle() }
        WallpaperPrefs.saveHomeSourceUrl(prefs, homeUrl)
    }

    @Test fun complementUpgradesTheSelectedLockBeforeApplyingIt() = runBlocking {
        saveHome()
        val outcome = WallpaperJobRunner.runLockComplement(ctx, 50, emptyArray(), emptyArray(), 1, 2, 0,
            downloadBitmap = { image(Color.RED) }, search = { _, _, _ -> SearchResult(newUrl, false) },
            upgradeFor = ::spec, fetchOriginal = { original() }, apply = { _, _, _, _, l ->
                val lock = requireNotNull(l)
                assertEquals(Color.YELLOW, lock.getPixel(lock.width/2, lock.height/2))
                WallpaperApplyResult(true, true)
            })
        assertTrue(outcome.ok)
    }

    @Test fun aLockReservedWhileComplementHdLoadsCannotBeDisplayedTwice() = runBlocking {
        saveHome()
        val outcome = WallpaperJobRunner.runLockComplement(ctx, 50, emptyArray(), emptyArray(), 1, 2, 0,
            downloadBitmap = { image(Color.RED) }, search = { _, _, _ -> SearchResult(newUrl, false) },
            upgradeFor = ::spec, fetchOriginal = {
                WallpaperPrefs.saveBufferSourceUrl(prefs, "b", newUrl, WallpaperPrefs.prefetchSnapshotFingerprint(prefs))
                original()
            }, apply = { _, _, _, _, _ -> error("reserved artwork must not be applied") })
        assertTrue(outcome.retryRecommended)
        assertFalse(WallpaperFiles.lockFile(ctx).exists())
    }
}
