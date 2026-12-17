package com.kuroshimira.nyanpasu.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/** Small perceptual hash used to recognize the same image served from different URLs. */
data class WallpaperImageFingerprint(val bits: Long, val meanLuminance: Int) {

    fun encode(): String = "%016x:%d".format(bits, meanLuminance)

    fun isNear(other: WallpaperImageFingerprint): Boolean =
        java.lang.Long.bitCount(bits xor other.bits) <= MAX_HAMMING_DISTANCE &&
            abs(meanLuminance - other.meanLuminance) <= MAX_MEAN_DELTA

    companion object {
        private const val SAMPLE_SIZE = 32
        private const val HASH_SIZE = 8
        private const val MAX_HAMMING_DISTANCE = 4
        private const val MAX_MEAN_DELTA = 28

        fun decode(value: String): WallpaperImageFingerprint? {
            val parts = value.split(':', limit = 2)
            if (parts.size != 2) return null
            val bits = parts[0].toULongOrNull(16)?.toLong() ?: return null
            val mean = parts[1].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            return WallpaperImageFingerprint(bits, mean)
        }

        fun fromFile(file: File): WallpaperImageFingerprint? {
            if (!file.isFile || file.length() <= 0L) return null
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            return try {
                fromBitmap(bitmap)
            } finally {
                bitmap.recycle()
            }
        }

        fun fromBitmap(bitmap: Bitmap): WallpaperImageFingerprint {
            val sample = Bitmap.createScaledBitmap(bitmap, SAMPLE_SIZE, SAMPLE_SIZE, true)
            val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
            sample.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
            if (sample !== bitmap) sample.recycle()

            val gray = DoubleArray(pixels.size)
            var mean = 0.0
            for (i in pixels.indices) {
                val pixel = pixels[i]
                val luminance =
                    (((pixel shr 16) and 0xff) * 299 + ((pixel shr 8) and 0xff) * 587 + (pixel and 0xff) * 114) / 1000.0
                gray[i] = luminance
                mean += luminance
            }
            mean /= gray.size

            val cosine = Array(HASH_SIZE) { frequency ->
                DoubleArray(SAMPLE_SIZE) { position ->
                    cos((2 * position + 1) * frequency * PI / (2 * SAMPLE_SIZE))
                }
            }
            val coefficients = DoubleArray(HASH_SIZE * HASH_SIZE - 1)
            var index = 0
            for (vertical in 0 until HASH_SIZE) {
                for (horizontal in 0 until HASH_SIZE) {
                    if (vertical == 0 && horizontal == 0) continue
                    var coefficient = 0.0
                    for (y in 0 until SAMPLE_SIZE) {
                        val verticalWeight = cosine[vertical][y]
                        val row = y * SAMPLE_SIZE
                        for (x in 0 until SAMPLE_SIZE) {
                            coefficient += gray[row + x] * verticalWeight * cosine[horizontal][x]
                        }
                    }
                    coefficients[index++] = coefficient
                }
            }
            val sorted = coefficients.sortedArray()
            val median = sorted[sorted.size / 2]
            var bits = 0L
            coefficients.forEachIndexed { bit, coefficient ->
                if (coefficient > median) bits = bits or (1L shl bit)
            }
            return WallpaperImageFingerprint(bits, mean.toInt().coerceIn(0, 255))
        }
    }
}
