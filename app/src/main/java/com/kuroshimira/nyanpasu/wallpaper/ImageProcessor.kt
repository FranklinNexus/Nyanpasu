package com.kuroshimira.nyanpasu.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import kotlin.math.roundToInt
/**
 * 🖼️ 图片处理工具类
 * 轻量级图片适配，用于将任意尺寸的图片适配到设备屏幕
 */
object ImageProcessor {

    private const val MIN_DOWNLOAD_MAX_PX = 2048
    private const val ABSOLUTE_DOWNLOAD_MAX_PX = 4096

    /** Coil 解码与兜底缩放的上限：最长边 ≈ 2× 屏幕，夹在 2048–4096。 */
    fun maxDownloadDimension(context: Context): Int {
        val size = screenSize(context)
        val longest = maxOf(size.x, size.y)
        return (longest * 2).coerceIn(MIN_DOWNLOAD_MAX_PX, ABSOLUTE_DOWNLOAD_MAX_PX)
    }

    @Suppress("DEPRECATION")
    private fun screenSize(context: Context): Point {
        // Workers have an application context. Its resource metrics can exclude the
        // navigation bar, but the wallpaper continues underneath it.
        val real = Point()
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(real)
        if (real.x <= 0 || real.y <= 0) {
            val dm = context.resources.displayMetrics
            real.set(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1))
        }
        val scale = ABSOLUTE_DOWNLOAD_MAX_PX.toDouble() / maxOf(real.x, real.y)
        if (scale < 1) real.set((real.x * scale).roundToInt().coerceAtLeast(1), (real.y * scale).roundToInt().coerceAtLeast(1))
        return real
    }

    /** 解码后若仍超大（如 Coil 未生效），按比例缩小以免 centerCrop OOM。 */
    fun downscaleIfNeeded(source: Bitmap, maxDimension: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= maxDimension) return source
        val scale = maxDimension.toFloat() / longest
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, h, true).also { scaled ->
            if (scaled !== source && !source.isRecycled) source.recycle()
        }
    }

    /**
     * Center-Crop 将图片适配到屏幕尺寸。
     * @param recycleSource 仅当调用方拥有 bitmap（如 Coil 下载）时设为 true
     */
    fun centerCrop(context: Context, originalBitmap: Bitmap, recycleSource: Boolean = false): Bitmap {
        val size = screenSize(context)
        return centerCropToSize(originalBitmap, size.x, size.y, recycleSource)
    }

    internal fun centerCropToSize(source: Bitmap, width: Int, height: Int, recycleSource: Boolean): Bitmap {
        if (recycleSource && source.width == width && source.height == height &&
            source.config == Bitmap.Config.ARGB_8888) return source

        // Select the source pixels first. Rounding the crop to whole pixels preserves
        // 1:1 detail, even when an odd number of columns must be removed.
        val sourceWidth = minOf(source.width, (source.height * (width.toDouble() / height)).roundToInt().coerceAtLeast(1))
        val sourceHeight = minOf(source.height, (source.width * (height.toDouble() / width)).roundToInt().coerceAtLeast(1))
        val left = (source.width - sourceWidth) / 2
        val top = (source.height - sourceHeight) / 2
        val crop = Rect(left, top, left + sourceWidth, top + sourceHeight)
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { isFilterBitmap = sourceWidth != width || sourceHeight != height }
        Canvas(result).drawBitmap(source, crop, Rect(0, 0, width, height), paint)
        if (recycleSource) source.recycle()
        return result
    }

    /**
     * OEM / 系统对 [WallpaperManager.setBitmap] 偶发只接受软件 ARGB；解码或 Coil 偶发 HARDWARE。
     * [Bitmap.Config.HARDWARE] 仅 API 26+ 存在，minSdk 24 时需在分支内引用以满足 Lint。
     */
    fun forWallpaperManager(bitmap: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return bitmap
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        return bitmap.copy(Bitmap.Config.ARGB_8888, true).also {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
}
