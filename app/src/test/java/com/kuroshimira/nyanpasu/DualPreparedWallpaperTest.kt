package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.search.SetuSearchEngine.SearchResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.BackgroundPrefetchScheduler
import com.kuroshimira.nyanpasu.work.PreparedWallpaperApplier
import com.kuroshimira.nyanpasu.work.WallpaperJobRunner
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
class DualPreparedWallpaperTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = WallpaperPrefs.prefs(context)
    private val homeUrl = "https://pixiv.cat/71201.jpg"
    private val lockUrl = "https://pixiv.cat/71202.jpg"
    private fun bitmap(color: Int) = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Before fun reset() {
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_HOME_STATE, 1).putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        WallpaperFiles.clearPrefetchBuffers(context)
        WallpaperFiles.homeFile(context).delete()
        WallpaperFiles.lockFile(context).delete()
    }

    private fun writeImage(name: String, color: Int) {
        val image = bitmap(color)
        try { WallpaperFiles.saveBitmapSafely(context, image, name) } finally { image.recycle() }
    }

    private fun reserve(slot: String, color: Int, url: String) {
        writeImage(WallpaperFiles.bufferFile(context, slot).name, color)
        WallpaperPrefs.saveBufferSourceUrl(prefs, slot, url, WallpaperPrefs.prefetchSnapshotFingerprint(prefs))
    }

    @Test fun eachProducerCanFillOneSlotAndTheConsumerUsesTheirFixedScreenAssignments() = runBlocking {
        suspend fun fill(slot: String, url: String, color: Int) = WallpaperJobRunner.run(
            context, WallpaperPrefs.DEFAULT_STYLE, emptyArray(), emptyArray(), 1, 2, 0, false, slot,
            WallpaperPrefs.recentUrlsForDedup(prefs), downloadBitmap = { bitmap(color) },
            search = { _, _, _ -> SearchResult(url, false) },
            apply = { _, _, _, _, _ -> error("a reservation must not write the system wallpaper") },
        )
        assertTrue(fill("b", lockUrl, Color.WHITE).ok)
        assertFalse(BackgroundPrefetchScheduler.hasPreparedForTargets(context))
        assertEquals(listOf("a"), BackgroundPrefetchScheduler.emptySlots(context))
        assertNull(PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
            error("a lock slot alone must not update either target")
        }))
        assertTrue(fill("a", homeUrl, Color.BLACK).ok)
        assertTrue(BackgroundPrefetchScheduler.hasPreparedForTargets(context))
        val expectedHome = WallpaperFiles.bufferFile(context, "a").readBytes()
        val expectedLock = WallpaperFiles.bufferFile(context, "b").readBytes()
        var calls = 0
        val outcome = PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, home, homeState, lockState, lock ->
            assertEquals(1 to 2, homeState to lockState)
            assertEquals(Color.BLACK, home.getPixel(home.width / 2, home.height / 2))
            val independent = requireNotNull(lock)
            assertEquals(Color.WHITE, independent.getPixel(independent.width / 2, independent.height / 2))
            calls++
            WallpaperApplyResult()
        })
        assertEquals(1, calls)
        assertTrue(outcome?.ok == true)
        assertArrayEquals(expectedHome, WallpaperFiles.homeFile(context).readBytes())
        assertArrayEquals(expectedLock, WallpaperFiles.lockFile(context).readBytes())
        assertEquals(homeUrl, WallpaperPrefs.readHomeSourceUrl(prefs))
        assertEquals(setOf("pixiv:71201", "pixiv:71202"), WallpaperPrefs.readRecentFetchedUrls(prefs))
        assertEquals(listOf("a", "b"), BackgroundPrefetchScheduler.emptySlots(context))
        assertNull(PreparedWallpaperApplier.tryApply(context))
    }

    @Test fun missingExpiredStaleCorruptMirroredOrVisuallyRepeatedLockNeverChangesEitherWallpaper() = runBlocking {
        for (defect in listOf("missing", "expired", "settings", "corrupt", "mirror", "pixels")) {
            reset()
            writeImage(WallpaperFiles.HOME, Color.BLUE)
            writeImage(WallpaperFiles.LOCK, Color.GREEN)
            val oldHome = WallpaperFiles.homeFile(context).readBytes()
            val oldLock = WallpaperFiles.lockFile(context).readBytes()
            reserve("a", Color.BLACK, homeUrl)
            val readyHome = WallpaperFiles.bufferFile(context, "a").readBytes()
            if (defect != "missing") reserve("b", if (defect == "pixels") Color.BLACK else Color.WHITE,
                if (defect == "mirror") "https://pixiv.re/71201.png" else lockUrl)
            val b = WallpaperFiles.bufferFile(context, "b")
            when (defect) {
                "expired" -> assertTrue(b.setLastModified(System.currentTimeMillis() - WallpaperFiles.PREFETCH_MAX_AGE_MS - 1000L))
                "settings" -> WallpaperPrefs.saveBufferSourceUrl(prefs, "b", lockUrl, "another-setting")
                "corrupt" -> b.writeBytes(byteArrayOf(1, 2, 3))
            }
            assertNull(defect, PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
                throw AssertionError("An incomplete or repeated pair reached the system for $defect")
            }))
            assertEquals(defect, listOf("b"), BackgroundPrefetchScheduler.emptySlots(context))
            assertArrayEquals(defect, readyHome, WallpaperFiles.bufferFile(context, "a").readBytes())
            assertArrayEquals(defect, oldHome, WallpaperFiles.homeFile(context).readBytes())
            assertArrayEquals(defect, oldLock, WallpaperFiles.lockFile(context).readBytes())
            assertTrue(WallpaperPrefs.readRecentFetchedUrls(prefs).isEmpty())
        }
    }

    @Test fun partialSystemAcceptanceConsumesPairAndOnlyRemembersDisplayedHome() = runBlocking {
        writeImage(WallpaperFiles.LOCK, Color.GREEN)
        reserve("a", Color.BLACK, homeUrl)
        reserve("b", Color.WHITE, lockUrl)
        val expectedHome = WallpaperFiles.bufferFile(context, "a").readBytes()
        val outcome = PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, lock ->
            assertNotNull(lock)
            WallpaperApplyResult(true, false)
        })
        assertEquals(false, outcome?.ok)
        assertEquals(WallpaperApplyResult(true, false), outcome?.applyResult)
        assertArrayEquals(expectedHome, WallpaperFiles.homeFile(context).readBytes())
        assertFalse(WallpaperFiles.lockFile(context).exists())
        assertEquals(setOf("pixiv:71201"), WallpaperPrefs.readRecentFetchedUrls(prefs))
        assertFalse(prefs.contains(WallpaperPrefs.KEY_LAST_SYSTEM_APPLY_STAMP))
        assertEquals(listOf("a", "b"), BackgroundPrefetchScheduler.emptySlots(context))
    }
}
