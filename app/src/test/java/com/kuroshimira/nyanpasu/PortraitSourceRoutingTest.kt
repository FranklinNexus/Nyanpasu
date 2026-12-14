package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.NetworkRoute
import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PortraitSourceRoutingTest {
    @Test fun stalledProviderCannotStarveIndependentPortraitSourceOnVpn() = runBlocking {
        var cancelled = false
        val url = SetuSearchEngine.withIndependentPortraitSource(0, false, NetworkRoute.VPN,
            primary = { try { awaitCancellation() } finally { cancelled = true } },
            independent = { "new portrait" }, headStartMs = 10)
        assertEquals("new portrait", url)
        assertTrue(cancelled)
    }

    @Test fun emptyIndependentSourceLeavesPrimaryAvailable() = runBlocking {
        val fallbackTried = kotlinx.coroutines.CompletableDeferred<Unit>()
        val url = SetuSearchEngine.withIndependentPortraitSource(0, false, NetworkRoute.RESTRICTED,
            primary = { fallbackTried.await(); "matching preferred style" },
            independent = { fallbackTried.complete(Unit); "" }, headStartMs = 10)
        assertEquals("matching preferred style", url)
    }

    @Test fun noExternalSearchForRequiredTagsOtherModesOrOffline() = runBlocking {
        for ((mode, required) in listOf(0 to true, 1 to false, 2 to false)) {
            assertEquals("usual", SetuSearchEngine.withIndependentPortraitSource(mode, required, NetworkRoute.NORMAL,
                primary = { "usual" }, independent = { error("outside mode or intent") }))
        }
        assertEquals("", SetuSearchEngine.withIndependentPortraitSource(0, false, NetworkRoute.OFFLINE,
            primary = { error("offline") }, independent = { error("offline") }))
    }
}
