package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.work.WallpaperJobRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class WallpaperLockComplementSnapshotTest {

    @Test
    fun staleComplementSnapshot_shortCircuitsBeforeSearchOrDownload() = runBlocking {
        var downloadCalled = false

        val outcome =
            WallpaperJobRunner.runLockComplement(
                context = RuntimeEnvironment.getApplication(),
                styleValue = 20,
                strictTags = arrayOf("cat"),
                softTags = emptyArray(),
                homeState = 1,
                lockState = 2,
                r18Mode = 0,
                downloadBitmap = {
                    downloadCalled = true
                    null
                },
                canPersist = { false },
            )

        assertTrue(outcome.superseded)
        assertFalse(downloadCalled)
    }
}
