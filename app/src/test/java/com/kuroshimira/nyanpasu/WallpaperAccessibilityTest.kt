package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.ui.wallpaperTargetStateDescriptionRes
import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperAccessibilityTest {
    @Test
    fun targetStates_haveDistinctDescriptions() {
        assertEquals(R.string.accessibility_wallpaper_off, wallpaperTargetStateDescriptionRes(0))
        assertEquals(R.string.accessibility_wallpaper_group_heart, wallpaperTargetStateDescriptionRes(1))
        assertEquals(R.string.accessibility_wallpaper_group_star, wallpaperTargetStateDescriptionRes(2))
    }
}
