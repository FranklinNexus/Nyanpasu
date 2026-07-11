package com.kuroshimira.nyanpasu

import android.app.WallpaperManager
import android.graphics.Bitmap
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.PreparedWallpaperApplier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        val manager = WallpaperManager.getInstance(context)
        assertNotNull(shadowOf(manager).getBitmap(WallpaperManager.FLAG_LOCK))
    }
}
