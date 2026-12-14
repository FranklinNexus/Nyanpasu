package com.kuroshimira.nyanpasu

import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperOemCompat
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.PreparedWallpaperApplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class WallpaperWriteCancellationTest {
    private val order = WallpaperOemCompat.syncApplyOrderFor("HUAWEI", "HUAWEI")

    @Test fun cancelledDualWriteConsumesThePairAndOnlyRecordsTheAcceptedHome() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = WallpaperPrefs.prefs(ctx)
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_HOME_STATE, 1).putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        val snapshot = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        fun reserve(slot: String, color: Int, id: String): WallpaperImageFingerprint {
            val picture = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888)
            try {
                picture.eraseColor(color)
                WallpaperFiles.saveBitmapSafely(ctx, picture, WallpaperFiles.bufferFile(ctx, slot).name)
                WallpaperPrefs.saveBufferSourceUrl(prefs, slot, "https://pixiv.cat/$id.jpg", snapshot)
                return WallpaperImageFingerprint.fromBitmap(picture)
            } finally { picture.recycle() }
        }
        val home = reserve("a", Color.BLACK, "1001")
        reserve("b", Color.WHITE, "1002")
        val writes = mutableListOf<Int>()
        val work = launch {
            val worker = coroutineContext.job
            PreparedWallpaperApplier.tryApply(ctx, applyWallpaper = { _, _, h, l, _ ->
                WallpaperApplier.applyInOrder(h, l, order, stepDelay = 80, reassertLock = true) { flag ->
                    writes.add(flag)
                    worker.cancel() // arrives while the first Binder call is returning success
                    true
                }
            })
        }
        work.join()
        assertTrue(work.isCancelled)
        assertEquals(listOf(FLAG_SYSTEM), writes)
        assertEquals(setOf("pixiv:1001"), WallpaperPrefs.readRecentFetchedUrls(prefs))
        assertEquals(setOf(home), WallpaperPrefs.readRecentImageFingerprints(prefs))
        for (slot in listOf("a", "b")) {
            assertNull(WallpaperPrefs.readBufferFingerprint(prefs, slot))
            assertFalse(WallpaperFiles.bufferFile(ctx, slot).exists())
        }
    }

    @Test fun huaweiSameImageKeepsLockHomeLockAndReturnsOnlyActualWritesOnCancellation() = runBlocking {
        val writes = mutableListOf<Int>()
        val complete = WallpaperApplier.applyInOrder(1, 1, order, 0, true) { flag ->
            writes.add(flag)
            writes.size != 3 // a failed lock reassertion cannot revoke the first receipt
        }
        assertEquals(listOf(FLAG_LOCK, FLAG_SYSTEM, FLAG_LOCK), writes)
        assertEquals(WallpaperApplyResult(true, true), complete)
        writes.clear()
        var partial: WallpaperApplyResult? = null
        launch {
            val worker = coroutineContext.job
            partial = WallpaperApplier.applyInOrder(1, 1, order, 80, true) { flag ->
                writes.add(flag)
                worker.cancel()
                true
            }
        }.join()
        assertEquals(listOf(FLAG_LOCK), writes)
        assertEquals(WallpaperApplyResult(false, true), partial)
        val beforeAnyWrite = runCatching {
            WallpaperApplier.applyInOrder(1, 1, order, 80, true) { throw CancellationException("stopped before set") }
        }.exceptionOrNull()
        assertTrue(beforeAnyWrite is CancellationException)
    }
}
