package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import androidx.work.WorkInfo
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(WallpaperWorkNames.APPLY_AUTO != WallpaperWorkNames.APPLY_PERIODIC)
        assertTrue(
            WallpaperWorkNames.TAG_AUTO_PERIODIC_TICK !=
                WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY,
        )
    }

    @Test
    fun enqueuedAutoWork_isActiveButNotRunning() {
        val info = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, emptySet())
        assertTrue(WallpaperWorkNames.isApplyUrgentActive(listOf(info)))
        assertTrue(!WallpaperWorkNames.isApplyRunning(listOf(info)))
    }

    @Test
    fun enqueuedManualWork_doesNotSupersedeAutomaticApply() {
        val info =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.ENQUEUED,
                setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH),
            )

        assertTrue(WallpaperWorkNames.isManualApplyActive(listOf(info)))
        assertFalse(WallpaperWorkNames.isManualApplyRunning(listOf(info)))
        assertTrue(
            WallpaperWorkNames.isManualApplyBlockingAuto(
                infos = listOf(info),
                activeManualId = info.id,
                activeManualIsStale = false,
            ),
        )
        assertFalse(
            WallpaperWorkNames.isManualApplyBlockingAuto(
                infos = listOf(info),
                activeManualId = info.id,
                activeManualIsStale = true,
            ),
        )
    }

    @Test
    fun runningManualWork_supersedesAutomaticApply() {
        val info =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.RUNNING,
                setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH),
            )

        assertTrue(WallpaperWorkNames.isManualApplyRunning(listOf(info)))
    }

    @Test
    fun scheduledWorkerOrdinaryFailure_keepsFutureRunsAlive() {
        assertTrue(WallpaperWorker.shouldCompleteSuccessfully(false, periodic = true, dailyChain = false))
        assertTrue(WallpaperWorker.shouldCompleteSuccessfully(false, periodic = false, dailyChain = true))
        assertTrue(!WallpaperWorker.shouldCompleteSuccessfully(false, periodic = false, dailyChain = false))
    }

    @Test
    fun newPeriodicApply_keepsRetrySemanticsWhileLegacyPeriodicWorkerStaysCompatible() {
        assertFalse(
            WallpaperWorker.isLegacyPeriodicWorker(
                setOf(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY),
            ),
        )
        assertTrue(
            WallpaperWorker.isLegacyPeriodicWorker(
                setOf(WallpaperWorkNames.TAG_AUTO_PERIODIC),
            ),
        )
    }
}
