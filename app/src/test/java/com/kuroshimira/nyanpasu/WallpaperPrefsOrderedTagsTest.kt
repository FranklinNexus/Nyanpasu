package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class WallpaperPrefsOrderedTagsTest {

    @Test
    fun orderedTags_roundTripAndDeduplicateCanonicalNames() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit().clear().commit()

        WallpaperPrefs.saveTagEntries(
            prefs,
            listOf(
                WallpaperPrefs.TagEntry("Cat Girl", true),
                WallpaperPrefs.TagEntry("rare_tag", false),
                WallpaperPrefs.TagEntry("cat   girl", false),
            ),
        )

        assertEquals(
            listOf(
                WallpaperPrefs.TagEntry("Cat Girl", true),
                WallpaperPrefs.TagEntry("rare_tag", false),
            ),
            WallpaperPrefs.readTagEntries(prefs),
        )
        val (strict, soft) = WallpaperPrefs.readTags(prefs)
        assertArrayEquals(arrayOf("Cat Girl"), strict)
        assertArrayEquals(arrayOf("rare_tag"), soft)
    }
}
