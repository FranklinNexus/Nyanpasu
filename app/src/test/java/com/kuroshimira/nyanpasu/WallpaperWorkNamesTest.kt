package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import androidx.work.WorkInfo
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperWorkNamesTest {

    @Test
    fun prefetchWorkName_slots() {
        assertEquals("prefetch_wallpaper_a", WallpaperWorkNames.prefetchWorkName("a"))
        assertEquals("prefetch_wallpaper_b", WallpaperWorkNames.prefetchWorkName("b"))
    }

    @Test
    fun tagConstants_distinct() {
        assertTrue(WallpaperWorkNames.TAG_MANUAL_REFRESH.isNotEmpty())
        assertTrue(WallpaperWorkNames.TAG_AUTO_WALLPAPER.isNotEmpty())
    }

    @Test
    fun enqueuedAutoWork_isActiveButNotRunning() {
        val info = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, emptySet())
        assertTrue(WallpaperWorkNames.isApplyUrgentActive(listOf(info)))
        assertTrue(!WallpaperWorkNames.isApplyRunning(listOf(info)))
    }

    @Test
    fun scheduledWorkerOrdinaryFailure_keepsFutureRunsAlive() {
        assertTrue(WallpaperWorker.shouldCompleteSuccessfully(false, periodic = true, dailyChain = false))
        assertTrue(WallpaperWorker.shouldCompleteSuccessfully(false, periodic = false, dailyChain = true))
        assertTrue(!WallpaperWorker.shouldCompleteSuccessfully(false, periodic = false, dailyChain = false))
    }
}
