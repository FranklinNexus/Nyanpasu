package com.kuroshimira.nyanpasu

import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import com.kuroshimira.nyanpasu.work.AutoWallpaperTickWorker
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AutoWallpaperTickWorkerTest {

    @Test
    fun staleEnqueuedApply_isReplaceableButRunningApplyIsKept() {
        val enqueued = WorkInfo(UUID.randomUUID(), WorkInfo.State.ENQUEUED, emptySet())
        val running = WorkInfo(UUID.randomUUID(), WorkInfo.State.RUNNING, emptySet())

        assertTrue(AutoWallpaperTickWorker.shouldEnqueuePeriodicApply(listOf(enqueued)))
        assertFalse(AutoWallpaperTickWorker.shouldEnqueuePeriodicApply(listOf(running)))
    }

    @Test
    fun runningApply_satisfiesTickWithoutAnotherEnqueue() = runBlocking {
        val running = WorkInfo(UUID.randomUUID(), WorkInfo.State.RUNNING, emptySet())
        var enqueueCount = 0

        val result =
            AutoWallpaperTickWorker.runTick(listOf(running)) {
                enqueueCount += 1
            }

        assertEquals(0, enqueueCount)
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun enqueueFailure_doesNotPutPeriodicClockIntoRetry() = runBlocking {
        val result =
            AutoWallpaperTickWorker.runTick(emptyList()) {
                throw IllegalStateException("simulated WorkManager enqueue failure")
            }

        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun successBackoffAndRecoveryCycles_allCompleteTickerSuccessfully() = runBlocking {
        val retryingApply =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.ENQUEUED,
                emptySet(),
                runAttemptCount = 3,
            )
        var enqueueCount = 0
        val results =
            listOf(emptyList(), listOf(retryingApply), emptyList()).map { existing ->
                AutoWallpaperTickWorker.runTick(existing) {
                    enqueueCount += 1
                }
            }

        // The middle ENQUEUED item represents an offline apply in retry backoff. It is replaceable.
        assertEquals(3, enqueueCount)
        assertTrue(results.all { it == ListenableWorker.Result.success() })
    }

    @Test
    fun obsoleteScheduleGeneration_isRejectedEvenWhenIntervalIndexMatches() {
        assertFalse(
            AutoWallpaperTickWorker.isCurrentSchedule(
                expectedScheduleIndex = 1,
                expectedScheduleGeneration = 4L,
                currentScheduleIndex = 1,
                currentScheduleGeneration = 5L,
            ),
        )
        assertTrue(
            AutoWallpaperTickWorker.isCurrentSchedule(
                expectedScheduleIndex = 1,
                expectedScheduleGeneration = 5L,
                currentScheduleIndex = 1,
                currentScheduleGeneration = 5L,
            ),
        )
    }
}
