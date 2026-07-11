package com.kuroshimira.nyanpasu

import androidx.work.WorkInfo
import com.kuroshimira.nyanpasu.work.WallpaperWorkObserver
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperWorkObserverTest {

    @Test
    fun runningToEnqueued_finishesPeriodicRun() {
        assertTrue(
            WallpaperWorkObserver.isPeriodicRunFinishedTransition(
                WorkInfo.State.RUNNING,
                WorkInfo.State.ENQUEUED,
            ),
        )
    }

    @Test
    fun initialEnqueued_doesNotFinishPeriodicRun() {
        assertFalse(
            WallpaperWorkObserver.isPeriodicRunFinishedTransition(
                null,
                WorkInfo.State.ENQUEUED,
            ),
        )
    }

    @Test
    fun runningToTerminalState_isNotPeriodicCompletionSignal() {
        assertFalse(
            WallpaperWorkObserver.isPeriodicRunFinishedTransition(
                WorkInfo.State.RUNNING,
                WorkInfo.State.SUCCEEDED,
            ),
        )
    }

    @Test
    fun periodicRetry_isNotReportedAsSuccessfulRun() {
        assertFalse(
            WallpaperWorkObserver.isPeriodicRunFinishedTransition(
                WorkInfo.State.RUNNING,
                WorkInfo.State.ENQUEUED,
                runAttemptCount = 1,
            ),
        )
    }
}
