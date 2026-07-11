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
}
