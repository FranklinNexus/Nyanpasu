package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.ui.WallpaperPreviewState
import com.kuroshimira.nyanpasu.ui.PreviewLoad
import com.kuroshimira.nyanpasu.ui.PreviewSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WallpaperPreviewTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun lockOnlyPreviewSurvivesRefreshAndModeChanges() {
        val state = WallpaperPreviewState(homeState = 0, lockState = 1)
        assertFalse(state.isPreviewingHome)
        state.isPreviewingHome = true // worker refreshed the preferred preview
        assertFalse(state.isPreviewingHome)
        state.homeState = 2 // independent wallpapers can switch
        assertTrue(state.isPreviewingHome)
        state.isPreviewingHome = false
        assertFalse(state.isPreviewingHome)
        state.lockState = 0
        assertTrue(state.isPreviewingHome)
    }

    @Test fun duplicateRequestsCoalesceButFileChangesAreReloaded() {
        val file = files.newFile("wallpaper.png").apply { writeText("old") }
        val source = PreviewSource.read(file)!!
        val loads = PreviewLoad()
        val first = loads.begin(source)!!
        assertNull(loads.begin(PreviewSource.read(file)!!))
        assertTrue(loads.finish(first, true))
        assertNull(loads.begin(source))
        file.writeText("replacement")
        val replacement = PreviewSource.read(file)!!
        assertTrue(loads.finish(loads.begin(replacement)!!, true))
        assertEquals(replacement, loads.displayed)
    }

    @Test fun failedDecodeCanBeRetriedAndStaleCompletionCannotReplaceSelection() {
        val home = PreviewSource(files.newFile("home"), 1, 1)
        val lock = PreviewSource(files.newFile("lock"), 1, 1)
        val loads = PreviewLoad()
        val stale = loads.begin(home)!!
        val selected = loads.begin(lock)!!
        assertFalse(loads.finish(stale, true))
        assertTrue(loads.finish(selected, false))
        assertNull(loads.displayed)
        assertTrue(loads.finish(loads.begin(lock)!!, true))
        assertEquals(lock, loads.displayed)
    }
}
