package com.kuroshimira.nyanpasu

import android.content.Context
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class WallpaperSystemSyncTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        WallpaperPrefs.prefs(context).edit().clear().commit()
        WallpaperFiles.homeFile(context).delete()
        WallpaperFiles.lockFile(context).delete()
    }

    @Test
    fun newlyEnabledTarget_requiresSyncEvenWhenWallpaperFileDidNotChange() {
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit()
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 1)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 0)
            .commit()
        WallpaperFiles.homeFile(context).writeBytes(byteArrayOf(1, 2, 3))
        WallpaperPrefs.markSystemSyncedIfComplete(
            context,
            homeState = 1,
            lockState = 0,
            result = WallpaperApplyResult(homeOk = true, lockOk = true),
        )
        assertFalse(WallpaperPrefs.needsSystemSync(context))

        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 1).commit()

        assertTrue(WallpaperPrefs.needsSystemSync(context))
    }

    @Test
    fun successfulApplyStoresTargetSnapshot() {
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit()
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 0)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 2)
            .commit()
        WallpaperFiles.lockFile(context).writeBytes(byteArrayOf(4, 5, 6))

        WallpaperPrefs.markSystemSyncedIfComplete(
            context,
            homeState = 0,
            lockState = 2,
            result = WallpaperApplyResult(homeOk = true, lockOk = true),
        )

        assertFalse(WallpaperPrefs.needsSystemSync(context))
    }

    @Test
    fun disabledTargets_doNotRequestSystemSync() {
        WallpaperPrefs.prefs(context).edit()
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 0)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 0)
            .commit()

        assertFalse(WallpaperPrefs.needsSystemSync(context))
    }
}
