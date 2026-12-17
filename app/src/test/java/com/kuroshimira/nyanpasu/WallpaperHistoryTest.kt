package com.kuroshimira.nyanpasu

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WallpaperHistoryTest {

    @Test
    fun undoResult_hasExpectedStates() {
        val names = WallpaperHistory.UndoResult.entries.map { it.name }
        assertTrue(names.contains("Restored"))
        assertTrue(names.contains("Empty"))
        assertEquals(4, WallpaperHistory.UndoResult.entries.size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun importsOnlyRetainedUndoPicturesOnceWithoutReadingTheGallery() {
        val context: Context = RuntimeEnvironment.getApplication()
        val prefs = WallpaperPrefs.prefs(context)
        val home = WallpaperFiles.homeFile(context)
        val lock = WallpaperFiles.lockFile(context)
        val savedHome = writePicture(home, Color.WHITE)
        val savedLock = writePicture(lock, Color.BLACK)
        WallpaperHistory.backup(context, WallpaperTargetMode.PINK, WallpaperTargetMode.BLUE)

        // Simulate an upgrade after the active images have changed. Only the undo copies count.
        writePicture(home, Color.GRAY)
        writePicture(lock, Color.GRAY)
        writePicture(File(context.filesDir, "history_1_home.png"), Color.YELLOW) // not in the undo stack
        val alreadySeen = WallpaperImageFingerprint(0x1234L, 90)
        WallpaperPrefs.appendRecentImageFingerprint(prefs, alreadySeen)
        val privateFilesOnly = object : ContextWrapper(context) {
            override fun getContentResolver(): ContentResolver = error("Undo migration must not query MediaStore")
        }
        WallpaperHistory.importRetainedSeenPictures(privateFilesOnly)
        val expected = setOf(alreadySeen, savedHome, savedLock)
        assertEquals(expected, WallpaperPrefs.readRecentImageFingerprints(prefs))

        // A fresh undo entry proves a second invocation does not scan the stack again.
        WallpaperHistory.backup(context, WallpaperTargetMode.PINK, WallpaperTargetMode.BLUE)
        WallpaperHistory.importRetainedSeenPictures(privateFilesOnly)
        assertEquals(expected, WallpaperPrefs.readRecentImageFingerprints(prefs))
    }

    private fun writePicture(file: File, color: Int): WallpaperImageFingerprint {
        val bitmap = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return WallpaperImageFingerprint.fromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }
}
