package com.kuroshimira.nyanpasu

import androidx.work.WorkInfo
import com.kuroshimira.nyanpasu.work.WallpaperWorkObserver
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperWorkObserverTest {

    @Test
    fun allThreeAutoApplyQueues_areMergedIntoBusyState() {
        val alarm = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, emptySet())
        val daily = WorkInfo(UUID.randomUUID(), WorkInfo.State.RUNNING, emptySet())
        val periodic = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, emptySet())

        val merged =
            WallpaperWorkObserver.mergeAutoApplyInfos(
                listOf(alarm),
                listOf(daily),
                listOf(periodic),
            )

        assertTrue(merged.map { it.id }.containsAll(listOf(alarm.id, daily.id, periodic.id)))
        assertTrue(WallpaperWorkNames.isApplyRunning(merged))
    }

    @Test
    fun enqueuedPeriodicApply_doesNotLockRefreshButton() {
        val periodic = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, emptySet())

        val merged = WallpaperWorkObserver.mergeAutoApplyInfos(emptyList(), emptyList(), listOf(periodic))

        assertFalse(WallpaperWorkNames.isApplyRunning(merged))
    }
}
