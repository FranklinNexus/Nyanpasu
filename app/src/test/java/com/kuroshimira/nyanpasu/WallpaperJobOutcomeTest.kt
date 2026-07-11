package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperFailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperJobOutcomeTest {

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
}
