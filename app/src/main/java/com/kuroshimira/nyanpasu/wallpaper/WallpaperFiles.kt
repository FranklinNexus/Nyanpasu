package com.kuroshimira.nyanpasu.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream

object WallpaperFiles {

    const val HOME = "wallpaper_home.png"
    const val LOCK = "wallpaper_lock.png"
    const val BUFFER_A = "wallpaper_buffer_a.png"
    const val BUFFER_B = "wallpaper_buffer_b.png"
    const val LEGACY_BUFFER = "wallpaper_buffer.png"
    internal const val PREFETCH_MAX_AGE_MS = 36L * 60L * 60L * 1_000L

    fun homeFile(context: Context): File = File(context.filesDir, HOME)
    fun lockFile(context: Context): File = File(context.filesDir, LOCK)
    fun bufferFile(context: Context, slot: String): File =
        File(context.filesDir, if (slot == "b") BUFFER_B else BUFFER_A)

    fun hasHomeWallpaper(context: Context): Boolean {
        val f = homeFile(context)
        return f.exists() && f.length() > 0L
    }

    /** 异色双图：主/锁文件均存在且内容不同。非双图模式恒为 true。 */
    fun isDualWallpaperComplete(context: Context): Boolean {
        val prefs = WallpaperPrefs.prefs(context)
        val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
        if (!WallpaperTargetMode.isDualMode(homeState, lockState)) return true
        val home = homeFile(context)
        val lock = lockFile(context)
        if (homeState > 0 && (!home.exists() || home.length() == 0L)) return false
        if (lockState > 0 && (!lock.exists() || lock.length() == 0L)) return false
        if (homeState > 0 && lockState > 0) {
            return !filesContentEqual(home, lock)
        }
        return true
    }

    fun firstReadyPrefetch(context: Context, expectedFingerprint: String? = null): File? {
        migrateLegacyBuffer(context)
        val prefs = WallpaperPrefs.prefs(context)
        val nowMillis = System.currentTimeMillis()
        val ready = listOf(
            File(context.filesDir, BUFFER_A),
            File(context.filesDir, BUFFER_B),
        ).filter { file ->
            if (!isPrefetchFresh(file, nowMillis)) {
                if (file.exists()) {
                    file.delete()
                    val slot = if (file.name == BUFFER_B) "b" else "a"
                    WallpaperPrefs.clearBufferSourceUrl(prefs, slot)
                }
                false
            } else {
                true
            }
        }
        val matched =
            if (expectedFingerprint == null) {
                ready
            } else {
                ready.filter { file ->
                    val slot = if (file.name == BUFFER_B) "b" else "a"
                    WallpaperPrefs.readBufferFingerprint(prefs, slot) == expectedFingerprint
                }
            }
        return matched.minByOrNull { it.lastModified() }
    }

    internal fun isPrefetchFresh(file: File, nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        val ageMillis = nowMillis - file.lastModified()
        return ageMillis in 0..PREFETCH_MAX_AGE_MS
    }

    fun migrateLegacyBuffer(context: Context) {
        val leg = File(context.filesDir, LEGACY_BUFFER)
        if (!leg.exists() || leg.length() == 0L) return
        val a = File(context.filesDir, BUFFER_A)
        if (!a.exists() || a.length() == 0L) {
            leg.copyTo(a, overwrite = true)
        }
        leg.delete()
    }

    /**
     * 校验预取文件可解码后，原子提升到主屏文件；成功才删除 [prefetch]。
     * @return false 表示预取损坏或 IO 失败，[prefetch] 保留
     */
    fun promotePrefetchToHome(context: Context, prefetch: File): Boolean {
        return promotePrefetch(context, prefetch, HOME)
    }

    fun promotePrefetchToLock(context: Context, prefetch: File): Boolean {
        return promotePrefetch(context, prefetch, LOCK)
    }

    private fun promotePrefetch(context: Context, prefetch: File, destinationName: String): Boolean {
        if (!prefetch.exists() || prefetch.length() == 0L) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(prefetch.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

        val destination = File(context.filesDir, destinationName)
        val tempFile = File(context.filesDir, "$destinationName.${System.nanoTime()}.tmp")
        return try {
            prefetch.copyTo(tempFile, overwrite = true)
            if (!tempFile.renameTo(destination)) {
                tempFile.copyTo(destination, overwrite = true)
                tempFile.delete()
            }
            prefetch.delete()
            true
        } catch (_: Exception) {
            tempFile.delete()
            false
        }
    }

    fun clearPrefetchBuffers(context: Context) {
        bufferFile(context, "a").delete()
        bufferFile(context, "b").delete()
        File(context.filesDir, LEGACY_BUFFER).delete()
    }

    /** 双图模式下若 lock 与 home 文件相同，删除 lock，避免预览/系统仍显示联动旧图。 */
    fun dropLockIfSameAsHome(context: Context): Boolean {
        val home = homeFile(context)
        val lock = lockFile(context)
        if (!home.exists() || home.length() == 0L || !lock.exists() || lock.length() == 0L) {
            return false
        }
        if (!filesContentEqual(home, lock)) return false
        return lock.delete()
    }

    fun filesContentEqual(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().use { inputA ->
            b.inputStream().use { inputB ->
                val bufA = ByteArray(8192)
                val bufB = ByteArray(8192)
                while (true) {
                    val readA = inputA.read(bufA)
                    val readB = inputB.read(bufB)
                    if (readA != readB) return false
                    if (readA <= 0) return true
                    for (i in 0 until readA) {
                        if (bufA[i] != bufB[i]) return false
                    }
                }
            }
        }
    }

    fun saveBitmapSafely(context: Context, bitmap: Bitmap, filename: String) {
        val tempFile = File(context.filesDir, "$filename.${System.nanoTime()}.tmp")
        val finalFile = File(context.filesDir, filename)
        try {
            FileOutputStream(tempFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            }
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }
}
