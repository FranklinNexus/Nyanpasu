package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class EndpointHealthTrackerTest {

    @Before
    fun setUp() = EndpointHealthTracker.resetForTests()

    @After
    fun tearDown() = EndpointHealthTracker.resetForTests()

    @Test
    fun measuredHealthyEndpoint_movesAheadOfFailingDefault() {
        val failing = "https://a.example/api"
        val healthy = "https://b.example/api"
        repeat(3) { EndpointHealthTracker.record(failing, success = false, elapsedMs = 1_000L) }
        EndpointHealthTracker.record(healthy, success = true, elapsedMs = 120L)

        assertEquals(listOf(healthy), EndpointHealthTracker.rank(listOf(failing, healthy)))
    }

    @Test
    fun switchingNetworkSession_discardsStaleRoutingHistory() {
        val first = "https://a.example/api"
        val second = "https://b.example/api"
        EndpointHealthTracker.switchSession("wifi-1")
        repeat(3) { EndpointHealthTracker.record(first, success = false, elapsedMs = 1_000L) }
        EndpointHealthTracker.switchSession("vpn-2")

        assertEquals(listOf(first, second), EndpointHealthTracker.rank(listOf(first, second)))
    }
}
