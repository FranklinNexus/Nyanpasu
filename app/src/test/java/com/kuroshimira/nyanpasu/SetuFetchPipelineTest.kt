package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.SetuFetchPipeline
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetuFetchPipelineTest {

    @Test
    fun primaryFastMiss_startsSecondaryWithoutHedgeDelay() = runBlocking {
        var result = ""
        val elapsed =
            measureTimeMillis {
                result =
                    SetuFetchPipeline.hedgedFetch(
                        hedgeDelayMs = 2_000L,
                        primaryCall = { "" },
                        secondaryCall = { "fallback" },
                    )
            }

        assertEquals("fallback", result)
        assertTrue("fast miss waited ${elapsed}ms", elapsed < 500L)
    }

    @Test
    fun fastPrimaryHit_doesNotStartSecondary() = runBlocking {
        val secondaryCalled = AtomicBoolean(false)
        val result =
            SetuFetchPipeline.hedgedFetch(
                hedgeDelayMs = 1_000L,
                primaryCall = { "primary" },
                secondaryCall = {
                    secondaryCalled.set(true)
                    "secondary"
                },
            )

        assertEquals("primary", result)
        assertFalse(secondaryCalled.get())
    }

    @Test
    fun hedgeLetsFastSecondaryBeatSlowPrimary() = runBlocking {
        val result =
            SetuFetchPipeline.hedgedFetch(
                hedgeDelayMs = 20L,
                primaryCall = {
                    delay(500L)
                    "primary"
                },
                secondaryCall = {
                    delay(10L)
                    "secondary"
                },
            )

        assertEquals("secondary", result)
    }

    @Test
    fun rejectedFastSecondary_doesNotCancelSlowAcceptedPrimary() = runBlocking {
        val primaryCompleted = AtomicBoolean(false)

        val result =
            SetuFetchPipeline.hedgedFetch(
                hedgeDelayMs = 10L,
                acceptCandidate = { it == "https://allowed.example/fresh.jpg" },
                primaryCall = {
                    delay(80L)
                    primaryCompleted.set(true)
                    "https://allowed.example/fresh.jpg"
                },
                secondaryCall = {
                    delay(5L)
                    "https://blocked.example/image.jpg"
                },
            )

        assertEquals("https://allowed.example/fresh.jpg", result)
        assertTrue(primaryCompleted.get())
    }

    @Test
    fun rejectedFastPrimary_startsSecondaryWithoutHedgeDelay() = runBlocking {
        var result = ""
        val elapsed =
            measureTimeMillis {
                result =
                    SetuFetchPipeline.hedgedFetch(
                        hedgeDelayMs = 2_000L,
                        acceptCandidate = { it != "https://allowed.example/recent.jpg" },
                        primaryCall = { "https://allowed.example/recent.jpg" },
                        secondaryCall = { "https://allowed.example/fresh.jpg" },
                    )
            }

        assertEquals("https://allowed.example/fresh.jpg", result)
        assertTrue("rejected primary waited ${elapsed}ms", elapsed < 500L)
    }
}
