package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import android.graphics.Color
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WallpaperImageFingerprintTest {

    @Test
    fun detectsSameImageAfterResize() {
        val original = patternedBitmap(320, 480)
        val resized = Bitmap.createScaledBitmap(original, 160, 240, true)
        try {
            val a = WallpaperImageFingerprint.fromBitmap(original)
            val b = WallpaperImageFingerprint.fromBitmap(resized)
            assertTrue(
                "same image hashes differ too much: a=${a.encode()} b=${b.encode()} " +
                    "distance=${java.lang.Long.bitCount(a.bits xor b.bits)}",
                a.isNear(b),
            )
            assertEquals(a, WallpaperImageFingerprint.decode(a.encode()))
        } finally {
            original.recycle()
            resized.recycle()
        }
    }

    @Test
    fun separatesVisuallyDifferentImages() {
        val light = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val dark = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        try {
            assertFalse(WallpaperImageFingerprint.fromBitmap(light)
                .isNear(WallpaperImageFingerprint.fromBitmap(dark)))
        } finally {
            light.recycle()
            dark.recycle()
        }
    }

    @Test
    fun rejectsMalformedEncodedHash() {
        assertEquals(null, WallpaperImageFingerprint.decode("invalid"))
        assertEquals(null, WallpaperImageFingerprint.decode("0000000000000000:999"))
    }

    private fun patternedBitmap(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val pixels = IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                when {
                    x in (width * 0.55f).toInt()..(width * 0.93f).toInt() &&
                        y in (height * 0.58f).toInt()..(height * 0.9f).toInt() -> Color.rgb(40, 160, 80)
                    ((x - width * 0.32f) * (x - width * 0.32f) +
                        (y - height * 0.35f) * (y - height * 0.35f)) < width * width * 0.04f -> Color.rgb(40, 90, 170)
                    else -> Color.rgb(230, 180, 120)
                }
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        }
}
