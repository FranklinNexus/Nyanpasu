package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetuSearchEngineTest {

    @Test
    fun distinctSearch_runsOnceWithAvoidUrlInRecentSet() = runBlocking {
        val avoidUrl = "https://i.pixiv.re/100_p0.jpg"
        val searchCtx =
            SetuSearchEngine.Context(
                styleValue = 50,
                strictTags = arrayOf("white_hair"),
                softTags = emptyArray(),
                recentUrls = setOf("https://i.pixiv.re/99_p0.jpg"),
            )
        var calls = 0

        val result =
            SetuSearchEngine.searchDistinctOnce(searchCtx, avoidUrl) { patched ->
                calls += 1
                assertTrue(avoidUrl in patched.recentUrls)
                assertTrue(searchCtx.recentUrls.all { it in patched.recentUrls })
                "https://i.pixiv.re/101_p0.jpg"
            }

        assertEquals("https://i.pixiv.re/101_p0.jpg", result)
        assertEquals(1, calls)
    }

    @Test
    fun duplicateResult_isRejectedWithoutStartingAnotherSearch() = runBlocking {
        val avoidUrl = "https://pixiv.cat/12345.jpg"
        val searchCtx =
            SetuSearchEngine.Context(
                styleValue = 50,
                strictTags = arrayOf("white_hair"),
                softTags = emptyArray(),
            )
        var calls = 0

        val result =
            SetuSearchEngine.searchDistinctOnce(searchCtx, avoidUrl) {
                calls += 1
                "https://i.pximg.net/img-original/12345_p0.jpg"
            }

        assertEquals("", result)
        assertEquals(1, calls)
    }
}
