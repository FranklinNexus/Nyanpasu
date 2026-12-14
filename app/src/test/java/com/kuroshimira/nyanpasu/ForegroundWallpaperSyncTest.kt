package com.kuroshimira.nyanpasu

import android.content.Context
import com.kuroshimira.nyanpasu.ui.ForegroundWallpaperSync
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ForegroundWallpaperSyncTest {
    private lateinit var context: Context

    @Before fun prepareDistinctStoredFiles() {
        context = RuntimeEnvironment.getApplication()
        WallpaperPrefs.prefs(context).edit().clear()
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 1)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 2)
            .commit()
        WallpaperFiles.homeFile(context).apply { writeBytes(byteArrayOf(1)); setLastModified(1_000) }
        WallpaperFiles.lockFile(context).apply { writeBytes(byteArrayOf(2)); setLastModified(1_000) }
        assertTrue(WallpaperFiles.isDualWallpaperComplete(context))
    }

    @Test fun deniedLockDoesNotReplayHomeOnObserverCallbacksButExplicitRetryAndResumeCanRecover() = runBlocking {
        var writes = 0
        val firstWrite = CompletableDeferred<Unit>()
        val sync = ForegroundWallpaperSync { _, _, _ ->
            writes++
            if (writes == 1) firstWrite.await()
            WallpaperApplyResult(homeOk = true, lockOk = writes == 3)
        }
        sync.onResume()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { sync.syncIfNeeded(context, 1, 2) }
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { sync.syncIfNeeded(context, 1, 2) }
        firstWrite.complete(Unit)
        first.join()
        observer.join()
        sync.syncIfNeeded(context, 1, 2)
        assertEquals(1, writes)
        assertTrue(WallpaperPrefs.needsSystemSync(context))

        sync.allowRetry()
        repeat(2) { sync.syncIfNeeded(context, 1, 2) }
        assertEquals(2, writes)
        sync.onPause()
        sync.syncIfNeeded(context, 1, 2)
        assertEquals(2, writes)
        sync.onResume()
        repeat(2) { sync.syncIfNeeded(context, 1, 2) }
        assertEquals(3, writes)
        assertFalse(WallpaperPrefs.needsSystemSync(context))
    }

    @Test fun replacingAnUnreadableFileRetriesWithoutLeavingTheScreen() = runBlocking {
        var attempts = 0
        val sync = ForegroundWallpaperSync { _, _, _ ->
            attempts++
            val repaired = WallpaperFiles.lockFile(context).length() > 1
            WallpaperApplyResult(homeOk = repaired, lockOk = repaired)
        }
        sync.onResume()
        repeat(3) { sync.syncIfNeeded(context, 1, 2) }
        assertEquals(1, attempts)
        assertTrue(WallpaperPrefs.needsSystemSync(context))
        WallpaperFiles.lockFile(context).apply { writeBytes(byteArrayOf(2, 3)); setLastModified(1_000) }
        sync.syncIfNeeded(context, 1, 2)
        assertEquals(2, attempts)
        assertFalse(WallpaperPrefs.needsSystemSync(context))
    }
}
