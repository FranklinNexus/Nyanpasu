package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SetuSearchEngineTest {

    @Test
    fun previouslyAppliedImage_isRejectedEvenAfterSearchFallbacks() {
        val recent = setOf("pixiv:12345")

        assertEquals(false, SetuSearchEngine.accept("https://pixiv.cat/12345.jpg", recent))
        assertEquals(true, SetuSearchEngine.accept("https://pixiv.cat/67890.jpg", recent))
    }
}
