package com.kuroshimira.nyanpasu

import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.kuroshimira.nyanpasu.ui.GallerySaveResult
import com.kuroshimira.nyanpasu.ui.WallpaperGallerySaver
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WallpaperGallerySaverTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun scopedSave_usesPendingRowAndFinalizesAfterCopy() {
        val source = temporaryFolder.newFile("source.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val uri = Uri.parse("content://media/external/images/media/7")
        val output = ByteArrayOutputStream()
        lateinit var inserted: ContentValues
        lateinit var finalized: ContentValues
        var deleted = false

        val result =
            WallpaperGallerySaver.saveScoped(
                source,
                "wallpaper.png",
                insert = { values -> ContentValues(values).also { inserted = it }; uri },
                openOutput = { output },
                finalize = { _, values -> ContentValues(values).also { finalized = it }; 1 },
                delete = { deleted = true; 1 },
            )

        assertEquals(GallerySaveResult.Ok, result)
        assertEquals(1, inserted.getAsInteger(MediaStore.Images.Media.IS_PENDING))
        assertEquals("${Environment.DIRECTORY_PICTURES}/Nyanpasu", inserted.getAsString(MediaStore.Images.Media.RELATIVE_PATH))
        assertEquals(0, finalized.getAsInteger(MediaStore.Images.Media.IS_PENDING))
        assertArrayEquals(source.readBytes(), output.toByteArray())
        assertFalse(deleted)
    }

    @Test
    fun scopedSave_deletesInsertedRowWhenOutputCannotBeOpened() {
        val source = temporaryFolder.newFile("source.png").apply { writeBytes(byteArrayOf(1)) }
        val uri = Uri.parse("content://media/external/images/media/8")
        var deleted = false

        val result =
            WallpaperGallerySaver.saveScoped(
                source,
                "wallpaper.png",
                insert = { uri },
                openOutput = { null },
                finalize = { _, _ -> 1 },
                delete = { deleted = true; 1 },
            )

        assertEquals(GallerySaveResult.Failed, result)
        assertTrue(deleted)
    }

    @Test
    fun legacyCopy_writesWallpaperIntoRequestedPicturesDirectory() {
        val source = temporaryFolder.newFile("source.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val pictures = temporaryFolder.newFolder("Pictures")

        val saved = WallpaperGallerySaver.copyLegacyWallpaper(source, pictures, "wallpaper.png")

        assertEquals(pictures, saved.parentFile)
        assertArrayEquals(source.readBytes(), saved.readBytes())
    }
}
