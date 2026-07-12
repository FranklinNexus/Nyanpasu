package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.LoliconSearchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LoliconSearchClientTest {

    @Test
    fun semanticNoMatch_doesNotTryAnotherMirror() = runBlocking {
        val calls = mutableListOf<String>()

        val result =
            LoliconSearchClient.fetchAcrossMirrors(listOf("official", "mirror")) { base ->
                calls.add(base)
                LoliconSearchClient.MirrorResult.NoMatch
            }

        assertEquals("", result)
        assertEquals(listOf("official"), calls)
    }

    @Test
    fun transportFailure_triesNextMirror() = runBlocking {
        val calls = mutableListOf<String>()

        val result =
            LoliconSearchClient.fetchAcrossMirrors(listOf("official", "mirror")) { base ->
                calls.add(base)
                if (base == "official") {
                    LoliconSearchClient.MirrorResult.Failure
                } else {
                    LoliconSearchClient.MirrorResult.Hit("https://i.pixiv.re/image.jpg")
                }
            }

        assertEquals("https://i.pixiv.re/image.jpg", result)
        assertEquals(listOf("official", "mirror"), calls)
    }

    @Test
    fun cancellation_isNeverConvertedToMirrorFailure() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                LoliconSearchClient.fetchAcrossMirrors(listOf("official", "mirror")) {
                    throw CancellationException("cancelled")
                }
            }
        }
    }
}
