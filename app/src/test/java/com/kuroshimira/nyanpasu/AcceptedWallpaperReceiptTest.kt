package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.search.SetuSearchEngine.SearchResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.PreparedWallpaperApplier
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperJobRunner
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptedWallpaperReceiptTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = WallpaperPrefs.prefs(context)
    private val homeUrl = "https://pixiv.cat/54101.jpg"
    private val lockUrl = "https://pixiv.cat/54102.jpg"
    private fun bitmap(color: Int) = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun reset(home: Int, lock: Int) {
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_HOME_STATE, home).putInt(WallpaperPrefs.KEY_LOCK_STATE, lock).commit()
        WallpaperFiles.homeFile(context).delete()
        WallpaperFiles.lockFile(context).delete()
        WallpaperFiles.clearPrefetchBuffers(context)
    }

    @Test fun supersededColdApplyRemembersOnlyTheScreenTheSystemAccepted() = runBlocking {
        reset(1, 2)
        var current = true
        var calls = 0
        lateinit var acceptedHash: WallpaperImageFingerprint
        val outcome = WallpaperJobRunner.run(
            context, 0, emptyArray(), emptyArray(), 1, 2, 0, true, "a", emptySet(),
            downloadBitmap = { bitmap(if (it == homeUrl) Color.BLACK else Color.WHITE) },
            canPersist = { current },
            search = { _, query, _ -> SearchResult(if (homeUrl in query.recentUrls) lockUrl else homeUrl, false) },
            apply = { _, _, _, _, lock ->
                calls++
                acceptedHash = WallpaperImageFingerprint.fromBitmap(requireNotNull(lock))
                prefs.edit().putInt(WallpaperPrefs.KEY_STYLE, 97).commit()
                WallpaperPrefs.saveHomeSourceUrl(prefs, "new-settings")
                current = false
                WallpaperApplyResult(false, true)
            },
        )
        assertEquals(1, calls)
        assertTrue(outcome.superseded)
        assertEquals(WallpaperApplyResult(false, true), WallpaperJobOutcome.fromWorkData(outcome.toWorkData()).applyResult)
        assertEquals(setOf(WallpaperImageIdentity.dedupeKey(lockUrl)), WallpaperPrefs.readRecentFetchedUrls(prefs))
        assertEquals(setOf(acceptedHash), WallpaperPrefs.readRecentImageFingerprints(prefs))
        assertEquals("new-settings", WallpaperPrefs.readHomeSourceUrl(prefs))
        assertFalse(WallpaperFiles.homeFile(context).exists())
        assertFalse(WallpaperFiles.lockFile(context).exists())
        assertFalse(prefs.contains(WallpaperPrefs.KEY_LAST_SYSTEM_APPLY_STAMP))
    }

    @Test fun preparedImageRemainsInHistoryWhenSettingsChangeAndSlotCannotReplay() = runBlocking {
        reset(1, 0)
        val snapshot = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        val candidate = bitmap(Color.RED)
        val hash = WallpaperImageFingerprint.fromBitmap(candidate)
        try {
            WallpaperFiles.saveBitmapSafely(context, candidate, WallpaperFiles.BUFFER_A)
        } finally { candidate.recycle() }
        WallpaperPrefs.saveBufferSourceUrl(prefs, "a", homeUrl, snapshot, hash)
        val outcome = PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
            prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
            WallpaperPrefs.saveHomeSourceUrl(prefs, "new-settings")
            WallpaperApplyResult()
        })
        assertTrue(outcome?.superseded == true)
        assertEquals(WallpaperApplyResult(true, false), outcome?.applyResult)
        assertEquals(setOf(WallpaperImageIdentity.dedupeKey(homeUrl)), WallpaperPrefs.readRecentFetchedUrls(prefs))
        assertEquals(setOf(hash), WallpaperPrefs.readRecentImageFingerprints(prefs))
        assertEquals("new-settings", WallpaperPrefs.readHomeSourceUrl(prefs))
        assertFalse(WallpaperFiles.homeFile(context).exists())
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
    }

    @Test fun coldAndPreparedSaveErrorsReportAcceptanceWithoutRetryingOrLosingHistory() = runBlocking {
        for (prepared in listOf(false, true)) {
            reset(1, 0)
            var calls = 0
            val home = WallpaperFiles.homeFile(context)
            val obstacle = home.resolve("keep")
            fun accept(): WallpaperApplyResult {
                calls++
                assertTrue(home.mkdir())
                assertTrue(obstacle.createNewFile())
                return WallpaperApplyResult()
            }
            try {
                val outcome = if (prepared) {
                    val image = bitmap(Color.RED)
                    try { WallpaperFiles.saveBitmapSafely(context, image, WallpaperFiles.BUFFER_A) } finally { image.recycle() }
                    WallpaperPrefs.saveBufferSourceUrl(prefs, "a", homeUrl, WallpaperPrefs.prefetchSnapshotFingerprint(prefs))
                    requireNotNull(PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ -> accept() }))
                } else {
                    WallpaperJobRunner.run(context, 0, emptyArray(), emptyArray(), 1, 0, 0, true, "a", emptySet(),
                        downloadBitmap = { bitmap(Color.RED) }, search = { _, _, _ -> SearchResult(homeUrl, false) },
                        apply = { _, _, _, _, _ -> accept() })
                }
                assertFalse(outcome.ok)
                assertEquals(WallpaperFailureKind.PREVIEW, outcome.failureKind)
                assertEquals(WallpaperApplyResult(true, false), outcome.applyResult)
                assertFalse(WallpaperWorker.shouldRetryPeriodicTransfer(outcome, 0))
                assertEquals(1, calls)
                assertEquals(setOf(WallpaperImageIdentity.dedupeKey(homeUrl)), WallpaperPrefs.readRecentFetchedUrls(prefs))
                assertEquals(1, WallpaperPrefs.readRecentImageFingerprints(prefs).size)
                assertFalse(prefs.contains(WallpaperPrefs.KEY_LAST_SYSTEM_APPLY_STAMP))
                assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
                assertFalse("Opening the app must not replay an older preview", WallpaperPrefs.needsSystemSync(context))
                prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 1).commit()
                assertTrue("A new target mode can sync", WallpaperPrefs.needsSystemSync(context))
                prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 0).commit()
                obstacle.delete()
                home.delete()
                assertFalse(WallpaperPrefs.needsSystemSync(context))
                val replacement = bitmap(Color.GREEN)
                try { WallpaperFiles.saveBitmapSafely(context, replacement, WallpaperFiles.HOME) } finally { replacement.recycle() }
                assertTrue("A newly saved preview can sync", WallpaperPrefs.needsSystemSync(context))
            } finally {
                obstacle.delete()
                home.delete()
            }
        }
    }
}
