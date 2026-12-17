package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import com.kuroshimira.nyanpasu.work.WallpaperPipeline
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperJobOutcomeTest {

    @Test
    fun partialDualApply_invalidatesOldStoredLock() {
        assertTrue(
            WallpaperPipeline.shouldInvalidateStoredLock(
                homeState = 1,
                lockState = 2,
                applyResult = WallpaperApplyResult(homeOk = true, lockOk = false),
            ),
        )
        assertFalse(
            WallpaperPipeline.shouldInvalidateStoredLock(
                homeState = 1,
                lockState = 1,
                applyResult = WallpaperApplyResult(homeOk = true, lockOk = false),
            ),
        )
    }

    @Test
    fun superseded_roundTripsThroughWorkData() {
        val restored =
            WallpaperJobOutcome.fromWorkData(
                WallpaperJobOutcome.superseded().toWorkData(),
            )

        assertTrue(restored.ok)
        assertTrue(restored.superseded)
        assertFalse(restored.applyResult.homeOk)
        assertFalse(restored.applyResult.lockOk)
    }

    @Test
    fun normalSuccess_isNotMarkedAsSuperseded() {
        val restored =
            WallpaperJobOutcome.fromWorkData(
                WallpaperJobOutcome(ok = true).toWorkData(),
            )

        assertTrue(restored.ok)
        assertFalse(restored.superseded)
    }

    @Test
    fun noMatchAndNetworkFailures_roundTripThroughWorkData() {
        val noMatch = WallpaperJobOutcome.fromWorkData(WallpaperJobOutcome.retryableNoMatch().toWorkData())
        val network = WallpaperJobOutcome.fromWorkData(WallpaperJobOutcome.networkUnavailable().toWorkData())

        assertEquals(WallpaperFailureKind.NO_MATCH, noMatch.failureKind)
        assertTrue(noMatch.retryRecommended)
        assertEquals(WallpaperFailureKind.NETWORK, network.failureKind)
        assertFalse(network.retryRecommended)
    }

    @Test
    fun periodicTransferFailures_retryTwiceWithoutRetryingContentMismatches() {
        val failures = listOf(
            WallpaperJobOutcome.downloadFailed(),
            WallpaperJobOutcome.searchTimedOut(),
            WallpaperJobOutcome.networkUnavailable(),
        )
        for (outcome in failures) {
            val restored = WallpaperJobOutcome.fromWorkData(outcome.toWorkData())
            assertTrue(WallpaperWorker.shouldRetryPeriodicTransfer(restored, 0))
            assertTrue(WallpaperWorker.shouldRetryPeriodicTransfer(restored, 1))
            assertFalse(WallpaperWorker.shouldRetryPeriodicTransfer(restored, 2))
        }
        assertFalse(WallpaperWorker.shouldRetryPeriodicTransfer(WallpaperJobOutcome.searchFailed(), 0))
    }

    @Test
    fun periodicTransferDoesNotReplayAnAlreadyAppliedTarget() {
        val failed = WallpaperJobOutcome.downloadFailed()
        for (result in listOf(WallpaperApplyResult(true, false), WallpaperApplyResult(false, true), WallpaperApplyResult())) {
            assertFalse(WallpaperWorker.shouldRetryPeriodicTransfer(failed.copy(applyResult = result), 0))
        }
        assertFalse(WallpaperWorker.shouldRetryPeriodicTransfer(failed.copy(ok = true), 0))
        assertFalse(WallpaperWorker.shouldRetryPeriodicTransfer(failed.copy(superseded = true), 0))
    }
}
