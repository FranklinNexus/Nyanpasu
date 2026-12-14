package com.kuroshimira.nyanpasu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.hardware.display.DisplayManager
import android.view.Display
import coil.ImageLoader
import coil.request.SuccessResult
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.work.wallpaperDecodeRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class WallpaperBitmapQualityTest {
    @Test
    fun nativeWidthLinesSurvivePngDownloadAndPhysicalPortraitCrop() = runBlocking {
        val context: Context = RuntimeEnvironment.getApplication()
        val displays = requireNotNull(context.getSystemService(DisplayManager::class.java))
        val display = requireNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY))
        shadowOf(display).apply { setRealWidth(1080); setRealHeight(2400) }
        val file = File.createTempFile("wallpaper-detail", ".png", context.cacheDir)
        val y = 1200
        val originalRow = IntArray(1083) { if (it % 2 == 0) Color.BLACK else Color.WHITE }
        val original = Bitmap.createBitmap(1083, 2400, Bitmap.Config.ARGB_8888)
        original.setPixels(originalRow, 0, original.width, 0, y, original.width, 1)
        file.outputStream().use { check(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        original.recycle()

        // Keep the local file fetch and decoder on this test's main looper.
        val loader = ImageLoader.Builder(context).dispatcher(Dispatchers.Unconfined).build()
        try {
            val limit = ImageProcessor.maxDownloadDimension(context)
            val request = wallpaperDecodeRequest(context, file, limit)
            val decoded = ((loader.execute(request) as SuccessResult).drawable as BitmapDrawable).bitmap
            assertEquals(1083, decoded.width)
            assertEquals(2400, decoded.height)
            val result = ImageProcessor.centerCrop(context, decoded, recycleSource = true)
            try {
                assertEquals(1080, result.width)
                assertEquals(2400, result.height)
                val displayed = IntArray(result.width)
                result.getPixels(displayed, 0, result.width, 0, y, result.width, 1)
                assertArrayEquals(originalRow.copyOfRange(1, 1081), displayed)
            } finally {
                result.recycle()
            }
        } finally {
            loader.shutdown()
            file.delete()
        }
    }
}
