package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.schedule.AutoResult
import com.kuroshimira.nyanpasu.schedule.LastAutoUpdate
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LastAutoUpdateTest {
    @Test fun receiptDistinguishesOfflineFromSourceFailureAndNoSystemWrite() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("receipts", 0)
        assertEquals(AutoResult.OFFLINE, AutoResult.from(WallpaperJobOutcome.networkUnavailable()))
        assertEquals(AutoResult.DOWNLOAD, AutoResult.from(WallpaperJobOutcome.downloadFailed()))
        assertEquals(AutoResult.NO_MATCH, AutoResult.from(WallpaperJobOutcome.searchFailed()))
        assertNull(AutoResult.from(WallpaperJobOutcome.superseded()))
        assertNull(AutoResult.from(WallpaperJobOutcome(true, WallpaperApplyResult(false, false))))
        val partial = WallpaperJobOutcome(false, WallpaperApplyResult(true, false))
        LastAutoUpdate.save(prefs, requireNotNull(AutoResult.from(partial)), 1234L)
        assertEquals(1234L to AutoResult.PARTIAL, LastAutoUpdate.read(prefs))
    }
}
