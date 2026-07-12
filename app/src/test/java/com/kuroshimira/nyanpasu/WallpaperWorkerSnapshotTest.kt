package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperWorkerSnapshotTest {

    @Test
    fun unchangedUrgentSnapshot_canPersist() {
        val fingerprint = fingerprint()

        assertTrue(
            WallpaperWorker.shouldPersistUrgentSnapshot(
                expectedFingerprint = fingerprint,
                currentFingerprint = fingerprint,
                manualGenerationAtStart = 7L,
                currentManualGeneration = 7L,
            ),
        )
    }

    @Test
    fun changedTagR18StyleOrTarget_rejectsUrgentPersistence() {
        val expected = fingerprint()
        val changedSnapshots =
            listOf(
                fingerprint(strictTags = arrayOf("landscape")),
                fingerprint(r18Mode = 2),
                fingerprint(styleValue = 80),
                fingerprint(homeState = 0, lockState = 2),
            )

        changedSnapshots.forEach { current ->
            assertFalse(
                WallpaperWorker.shouldPersistUrgentSnapshot(
                    expectedFingerprint = expected,
                    currentFingerprint = current,
                    manualGenerationAtStart = 7L,
                    currentManualGeneration = 7L,
                ),
            )
        }
    }

    @Test
    fun newerManualGeneration_rejectsOlderUrgentPersistence() {
        val fingerprint = fingerprint()

        assertFalse(
            WallpaperWorker.shouldPersistUrgentSnapshot(
                expectedFingerprint = fingerprint,
                currentFingerprint = fingerprint,
                manualGenerationAtStart = 7L,
                currentManualGeneration = 8L,
            ),
        )
    }

    @Test
    fun complementRequiresUnchangedHomeIdentityAndFileStamp() {
        assertTrue(
            WallpaperWorker.shouldPersistComplementSnapshot(
                settingsSnapshotValid = true,
                expectedSourceUrl = "https://i.pximg.net/a.jpg",
                currentSourceUrl = "https://i.pximg.net/a.jpg",
                expectedLength = 1_024L,
                currentLength = 1_024L,
                expectedLastModified = 99L,
                currentLastModified = 99L,
            ),
        )
        assertFalse(
            WallpaperWorker.shouldPersistComplementSnapshot(
                settingsSnapshotValid = true,
                expectedSourceUrl = "https://i.pximg.net/a.jpg",
                currentSourceUrl = "https://i.pximg.net/b.jpg",
                expectedLength = 1_024L,
                currentLength = 2_048L,
                expectedLastModified = 99L,
                currentLastModified = 100L,
            ),
        )
    }

    private fun fingerprint(
        styleValue: Int = 20,
        r18Mode: Int = 0,
        homeState: Int = 1,
        lockState: Int = 0,
        strictTags: Array<String> = arrayOf("cat"),
    ): String =
        WallpaperPrefs.prefetchSnapshotFingerprint(
            styleValue = styleValue,
            r18Mode = r18Mode,
            homeState = homeState,
            lockState = lockState,
            strictTags = strictTags,
            softTags = arrayOf("night"),
        )
}
