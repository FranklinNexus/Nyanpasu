package com.kuroshimira.nyanpasu

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.PreparedWallpaperApplier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class PreparedWallpaperApplierTest {

    @Test
    fun lockOnlyPreparedWallpaper_isAppliedAndPromotedToLockFile() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        WallpaperFiles.clearPrefetchBuffers(context)
        WallpaperFiles.lockFile(context).delete()
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit()
            .clear()
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 0)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 2)
            .apply()
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        val prepared = WallpaperFiles.bufferFile(context, "a")
        val bitmap = Bitmap.createBitmap(900, 1_600, Bitmap.Config.ARGB_8888)
        try {
            WallpaperFiles.saveBitmapSafely(context, bitmap, WallpaperFiles.BUFFER_A)
        } finally {
            bitmap.recycle()
        }
        WallpaperPrefs.saveBufferSourceUrl(prefs, "a", "https://i.pximg.net/test.jpg", fingerprint)

        val outcome = PreparedWallpaperApplier.tryApply(context)

        assertTrue(outcome?.ok == true)
        assertTrue(WallpaperFiles.lockFile(context).length() > 0L)
        assertFalse(prepared.exists())
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
        val manager = WallpaperManager.getInstance(context)
        assertNotNull(shadowOf(manager).getBitmap(WallpaperManager.FLAG_LOCK))
    }

    @Test
    fun failedOldestSlot_isDiscardedAndNextSlotIsApplied() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        savePrepared(context, "a", Color.RED, fingerprint, modifiedAt = 1_000L)
        savePrepared(context, "b", Color.BLUE, fingerprint, modifiedAt = 2_000L)
        var attempts = 0

        val outcome =
            PreparedWallpaperApplier.tryApply(
                context = context,
                applyWallpaper = { _, _, _, _ ->
                    attempts += 1
                    WallpaperApplyResult(homeOk = attempts > 1)
                },
            )

        assertTrue(outcome?.ok == true)
        assertEquals(2, attempts)
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
        assertFalse(WallpaperFiles.bufferFile(context, "b").exists())
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
    }

    @Test
    fun allFailedSlots_areNotReplayedOnNextAttempt() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        savePrepared(context, "a", Color.RED, fingerprint, modifiedAt = 1_000L)
        savePrepared(context, "b", Color.BLUE, fingerprint, modifiedAt = 2_000L)
        var attempts = 0
        val alwaysFail: suspend (android.content.Context, Bitmap, Int, Int) -> WallpaperApplyResult =
            { _, _, _, _ ->
                attempts += 1
                WallpaperApplyResult(homeOk = false)
            }

        val first = PreparedWallpaperApplier.tryApply(context, applyWallpaper = alwaysFail)
        val second = PreparedWallpaperApplier.tryApply(context, applyWallpaper = alwaysFail)

        assertNull(first)
        assertNull(second)
        assertEquals(2, attempts)
        listOf("a", "b").forEach { slot ->
            assertFalse(WallpaperFiles.bufferFile(context, slot).exists())
            assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, slot))
            assertNull(WallpaperPrefs.readBufferFingerprint(prefs, slot))
        }
    }

    @Test
    fun exceptionFromOldestSlot_discardsItAndContinuesWithNextSlot() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        savePrepared(context, "a", Color.RED, fingerprint, modifiedAt = 1_000L)
        savePrepared(context, "b", Color.BLUE, fingerprint, modifiedAt = 2_000L)
        var attempts = 0

        val outcome =
            PreparedWallpaperApplier.tryApply(
                context = context,
                applyWallpaper = { _, _, _, _ ->
                    attempts += 1
                    if (attempts == 1) throw IllegalStateException("simulated OEM apply error")
                    WallpaperApplyResult()
                },
            )

        assertTrue(outcome?.ok == true)
        assertEquals(2, attempts)
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
    }

    @Test
    fun appliedSlotThatBecomesSuperseded_isInvalidated() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        savePrepared(context, "a", Color.GREEN, fingerprint, modifiedAt = 1_000L)
        var applyCompleted = false

        val outcome =
            PreparedWallpaperApplier.tryApply(
                context = context,
                canConsume = { !applyCompleted },
                applyWallpaper = { _, _, _, _ ->
                    applyCompleted = true
                    WallpaperApplyResult()
                },
            )

        assertTrue(outcome?.superseded == true)
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
    }

    private fun prepareHomeOnlyState(context: android.content.Context): android.content.SharedPreferences {
        WallpaperFiles.clearPrefetchBuffers(context)
        WallpaperFiles.homeFile(context).delete()
        return WallpaperPrefs.prefs(context).also { prefs ->
            prefs.edit()
                .clear()
                .putInt(WallpaperPrefs.KEY_HOME_STATE, 1)
                .putInt(WallpaperPrefs.KEY_LOCK_STATE, 0)
                .commit()
        }
    }

    private fun savePrepared(
        context: android.content.Context,
        slot: String,
        color: Int,
        fingerprint: String,
        modifiedAt: Long,
    ) {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        try {
            WallpaperFiles.saveBitmapSafely(context, bitmap, if (slot == "b") WallpaperFiles.BUFFER_B else WallpaperFiles.BUFFER_A)
        } finally {
            bitmap.recycle()
        }
        WallpaperFiles.bufferFile(context, slot).setLastModified(modifiedAt)
        WallpaperPrefs.saveBufferSourceUrl(
            WallpaperPrefs.prefs(context),
            slot,
            "https://example.com/$slot.jpg",
            fingerprint,
        )
    }
}
