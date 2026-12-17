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
        prepared.setLastModified(System.currentTimeMillis())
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
                applyWallpaper = { _, _, _, _, _ ->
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
        val alwaysFail: suspend (android.content.Context, Bitmap, Int, Int, Bitmap?) -> WallpaperApplyResult =
            { _, _, _, _, _ ->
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
    fun preparedImageIsDiscardedWhenVisualMatchesCurrentWallpaperAcrossDifferentUrl() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        val current = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            WallpaperFiles.saveBitmapSafely(context, current, WallpaperFiles.HOME)
        } finally {
            current.recycle()
        }
        savePrepared(context, "a", Color.RED, fingerprint, modifiedAt = 1_000L)
        prefs.edit().putString(WallpaperPrefs.KEY_BUFFER_URL_A, "https://different-cdn.example/new-url.png").commit()
        var applyCalls = 0

        val outcome = PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
            applyCalls++
            WallpaperApplyResult(homeOk = true)
        })

        assertNull(outcome)
        assertEquals(0, applyCalls)
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
    }

    @Test
    fun partiallyAcceptedWallpaperPersistsOnlySuccessfulTargetsWithoutTryingAnotherSlot() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        for (result in listOf(WallpaperApplyResult(true, false), WallpaperApplyResult(false, true))) {
            val prefs = prepareHomeOnlyState(context)
            WallpaperFiles.lockFile(context).delete()
            prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 1).commit()
            val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
            savePrepared(context, "a", Color.RED, fingerprint, 1_000L)
            savePrepared(context, "b", Color.BLUE, fingerprint, 2_000L)
            var calls = 0

            val outcome = PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
                calls++
                result
            })

            assertEquals(1, calls)
            assertEquals(false, outcome?.ok)
            assertEquals(result, outcome?.applyResult)
            val saved = if (result.homeOk) WallpaperFiles.homeFile(context) else WallpaperFiles.lockFile(context)
            val untouched = if (result.homeOk) WallpaperFiles.lockFile(context) else WallpaperFiles.homeFile(context)
            assertTrue(saved.isFile && saved.length() > 0L)
            assertFalse(untouched.exists())
            assertFalse(prefs.contains(WallpaperPrefs.KEY_LAST_SYSTEM_APPLY_STAMP))
            assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
            assertTrue(WallpaperFiles.bufferFile(context, "b").isFile)
            assertEquals(fingerprint, WallpaperPrefs.readBufferFingerprint(prefs, "b"))
        }
    }

    @Test
    fun localSaveFailureAfterBothTargetsAcceptedStopsWithoutApplyingSecondSlot() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 1).commit()
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        savePrepared(context, "a", Color.RED, fingerprint, 1_000L)
        savePrepared(context, "b", Color.BLUE, fingerprint, 2_000L)
        var calls = 0
        val lockCache = WallpaperFiles.lockFile(context)
        lockCache.delete()
        assertTrue(lockCache.mkdir())
        val obstacle = lockCache.resolve("keep")
        assertTrue(obstacle.createNewFile())
        try {
            val outcome = PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
                calls++
                WallpaperApplyResult(true, true)
            })
            assertEquals(1, calls)
            assertEquals(false, outcome?.ok)
            assertEquals(WallpaperApplyResult(true, true), outcome?.applyResult)
            assertFalse(prefs.contains(WallpaperPrefs.KEY_LAST_SYSTEM_APPLY_STAMP))
            assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
            assertTrue(WallpaperFiles.bufferFile(context, "b").isFile)
            assertEquals(fingerprint, WallpaperPrefs.readBufferFingerprint(prefs, "b"))
        } finally {
            obstacle.delete()
            lockCache.delete()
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
                applyWallpaper = { _, _, _, _, _ ->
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
        savePrepared(context, "a", Color.GREEN, fingerprint, 1_000L)
        var applyCompleted = false

        val outcome = PreparedWallpaperApplier.tryApply(
            context = context,
            canConsume = { !applyCompleted },
            applyWallpaper = { _, _, _, _, _ ->
                applyCompleted = true
                WallpaperApplyResult()
            },
        )

        assertTrue(outcome?.superseded == true)
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
    }

    @Test
    fun changedModeDuringBackupNeverAppliesOldPreparedImage() = runBlocking {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        savePrepared(context, "a", android.graphics.Color.RED, WallpaperPrefs.prefetchSnapshotFingerprint(prefs), 1)
        var backupCalled = false
        val result = PreparedWallpaperApplier.tryApply(
            context,
            backup = {
                backupCalled = true
                prefs.edit().putInt(WallpaperPrefs.KEY_R18_MODE, 2).apply()
            },
            applyWallpaper = { _, _, _, _, _ -> error("settings changed during backup") },
        )
        assertTrue(backupCalled)
        assertNull(result)
        assertTrue(WallpaperFiles.bufferFile(context, "a").exists())
    }

    @Test
    fun queueFromBeforeTasteFilteringIsNotAppliedOverExistingWallpaper() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = prepareHomeOnlyState(context)
        val visible = WallpaperFiles.homeFile(context)
        visible.writeBytes(byteArrayOf(7, 9, 11))
        // A real old release stores a v5 digest; neither a fresh timestamp nor an empty tag list
        // makes its unreviewed candidates eligible under the new filtering policy.
        val oldStamp = "v5:" + "a".repeat(64)
        savePrepared(context, "a", Color.RED, oldStamp, modifiedAt = 1_000L)
        assertNull(PreparedWallpaperApplier.tryApply(context, applyWallpaper = { _, _, _, _, _ ->
            throw AssertionError("Unfiltered wallpaper reached the system")
        }))
        assertTrue(com.kuroshimira.nyanpasu.work.BackgroundPrefetchScheduler.emptySlots(context).contains("a"))
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
        assertNull(WallpaperPrefs.readBufferFingerprint(prefs, "a"))
        assertTrue(visible.readBytes().contentEquals(byteArrayOf(7, 9, 11)))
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
        WallpaperFiles.bufferFile(context, slot).setLastModified(System.currentTimeMillis() - 10_000L + modifiedAt)
        WallpaperPrefs.saveBufferSourceUrl(
            WallpaperPrefs.prefs(context),
            slot,
            "https://example.com/$slot.jpg",
            fingerprint,
        )
    }
}
