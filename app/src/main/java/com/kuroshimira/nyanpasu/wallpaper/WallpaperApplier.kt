package com.kuroshimira.nyanpasu.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 主屏 / 锁屏壁纸写入结果，供 Worker 与 UI 共用。 */
data class WallpaperApplyResult(
    val homeOk: Boolean = true,
    val lockOk: Boolean = true,
) {
    val fullySucceeded: Boolean get() = homeOk && lockOk
    val homeFailed: Boolean get() = !homeOk
    val lockFailed: Boolean get() = !lockOk
}

object WallpaperApplier {

    private const val TAG = "WallpaperApplier"

    fun isSyncMode(homeState: Int, lockState: Int): Boolean =
        WallpaperTargetMode.isSyncMode(homeState, lockState)

    /** 低层写入；一般应通过 [applyForStates] 调用以走 OEM 策略。 */
    suspend fun setWallpaper(context: Context, bitmap: Bitmap, which: Int): Boolean =
        withContext(Dispatchers.IO) { setWallpaperWithRetry(context, bitmap, which) }

    /** 按 Home/Lock 三态写入系统壁纸；独立锁屏可传入 [lockBitmap]。 */
    suspend fun applyForStates(
        context: Context,
        homeBitmap: Bitmap,
        homeState: Int,
        lockState: Int,
        lockBitmap: Bitmap? = null,
    ): WallpaperApplyResult {
        val dual = WallpaperTargetMode.isDualMode(homeState, lockState)

        if (dual && lockBitmap == null) {
            Log.w(TAG, "Skip apply: dual mode but no lock bitmap")
            return WallpaperApplyResult(homeOk = false, lockOk = false)
        }

        val order = WallpaperOemCompat.syncApplyOrder()
        return applyInOrder(homeState, lockState, order, WallpaperOemCompat.stepDelayMs(),
            WallpaperOemCompat.shouldReassertLockAfterHome()) { which ->
            val bitmap = if (dual && which == WallpaperManager.FLAG_LOCK) requireNotNull(lockBitmap) else homeBitmap
            setWallpaperWithRetry(context, bitmap, which)
        }.also { Log.d(TAG, "applyForStates home=$homeState lock=$lockState oem=$order result=$it") }
    }

    /** 将已保存的主/锁屏文件写入系统壁纸（预览与系统不同步时补救）。 */
    suspend fun applyFromStoredFiles(
        context: Context,
        homeState: Int,
        lockState: Int,
    ): WallpaperApplyResult {
        val dual = WallpaperTargetMode.isDualMode(homeState, lockState)
        val sync = isSyncMode(homeState, lockState)
        val homeFile = WallpaperFiles.homeFile(context)
        val lockFile = WallpaperFiles.lockFile(context)

        var homeBitmap: Bitmap? = null
        var lockBitmap: Bitmap? = null
        return try {
            when {
                dual -> {
                    if (!homeFile.exists() || !lockFile.exists()) {
                        return WallpaperApplyResult(homeOk = false, lockOk = false)
                    }
                    homeBitmap = decodeStored(context, homeFile) ?: return WallpaperApplyResult(homeOk = false, lockOk = false)
                    lockBitmap = decodeStored(context, lockFile) ?: return WallpaperApplyResult(homeOk = false, lockOk = false)
                    applyForStates(context, homeBitmap, homeState, lockState, lockBitmap)
                }
                homeState > 0 && lockState > 0 && sync -> {
                    if (!homeFile.exists()) return WallpaperApplyResult(homeOk = false, lockOk = false)
                    homeBitmap = decodeStored(context, homeFile) ?: return WallpaperApplyResult(homeOk = false, lockOk = false)
                    applyForStates(context, homeBitmap, homeState, lockState)
                }
                homeState > 0 -> {
                    if (!homeFile.exists()) return WallpaperApplyResult(homeOk = false, lockOk = false)
                    homeBitmap = decodeStored(context, homeFile) ?: return WallpaperApplyResult(homeOk = false, lockOk = false)
                    applyForStates(context, homeBitmap, homeState, lockState)
                }
                lockState > 0 -> {
                    if (!lockFile.exists()) return WallpaperApplyResult(homeOk = false, lockOk = false)
                    lockBitmap = decodeStored(context, lockFile) ?: return WallpaperApplyResult(homeOk = false, lockOk = false)
                    applyForStates(context, lockBitmap, homeState, lockState)
                }
                else -> WallpaperApplyResult(homeOk = true, lockOk = true)
            }
        } finally {
            homeBitmap?.takeIf { !it.isRecycled }?.recycle()
            lockBitmap
                ?.takeIf { it !== homeBitmap && !it.isRecycled }
                ?.recycle()
        }
    }

    private fun decodeStored(context: Context, file: java.io.File): Bitmap? {
        val raw = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        return ImageProcessor.downscaleIfNeeded(raw, ImageProcessor.maxDownloadDimension(context))
    }

    internal suspend fun applyInOrder(
        homeState: Int, lockState: Int, order: WallpaperOemCompat.SyncApplyOrder,
        stepDelay: Long, reassertLock: Boolean, write: suspend (Int) -> Boolean,
    ): WallpaperApplyResult {
        val home = WallpaperManager.FLAG_SYSTEM
        val lock = WallpaperManager.FLAG_LOCK
        var accepted = 0
        try {
            withContext(Dispatchers.IO) {
                suspend fun put(which: Int): Boolean {
                    currentCoroutineContext().ensureActive()
                    // The binder call and this receipt run on the same dispatcher. Cancellation
                    // during a successful call must not discard its result on the return trip.
                    val ok = write(which)
                    if (ok) accepted = accepted or which
                    return ok
                }
                if (isSyncMode(homeState, lockState) && order == WallpaperOemCompat.SyncApplyOrder.LOCK_HOME_LOCK) {
                    put(lock); delay(stepDelay)
                    put(home); delay(stepDelay)
                    put(lock)
                } else if (homeState > 0) {
                    if (put(home) && lockState > 0) {
                        delay(stepDelay); put(lock)
                        if (reassertLock) { delay(stepDelay); put(lock) }
                    }
                } else if (lockState > 0) put(lock)
            }
        } catch (e: CancellationException) {
            // The caller records these irreversible writes before its next suspension.
            if (accepted == 0) throw e
        }
        return WallpaperApplyResult(homeState <= 0 || (accepted and home) != 0,
            lockState <= 0 || (accepted and lock) != 0)
    }

    private suspend fun setWallpaperWithRetry(
        context: Context,
        bitmap: Bitmap,
        which: Int,
    ): Boolean {
        val isLock = which and WallpaperManager.FLAG_LOCK != 0
        val attempts = WallpaperOemCompat.retryCount()
        val retryDelay = WallpaperOemCompat.retryDelayMs()
        val allowBackupVariants =
            when {
                isLock && WallpaperOemCompat.preferNoBackupForLock() ->
                    listOf(false, true)
                else ->
                    listOf(true, false)
            }

        repeat(attempts) { attempt ->
            for (allowBackup in allowBackupVariants) {
                currentCoroutineContext().ensureActive()
                val copy = copyForWallpaperApply(bitmap) ?: continue
                val ok = trySetBitmap(context, copy, which, allowBackup)
                if (copy !== bitmap && !copy.isRecycled) copy.recycle()
                if (ok) return true
            }
            if (attempt < attempts - 1 && retryDelay > 0) {
                delay(retryDelay)
            }
        }
        Log.e(TAG, "setBitmap exhausted retries which=$which")
        return false
    }

    private fun trySetBitmap(
        context: Context,
        bitmap: Bitmap,
        which: Int,
        allowBackup: Boolean,
    ): Boolean {
        val safe = ImageProcessor.forWallpaperManager(bitmap)
        val ownsSafe = safe !== bitmap
        return try {
            WallpaperManager.getInstance(context.applicationContext).setBitmap(safe, null, allowBackup, which)
            verifyApplied(context, which)
        } catch (e: Exception) {
            Log.w(TAG, "setBitmap failed which=$which backup=$allowBackup: ${e.message}")
            false
        } finally {
            if (ownsSafe && !safe.isRecycled) safe.recycle()
        }
    }

    /** API 24+ 轻量校验；部分 OEM getWallpaperId 误报 -1，setBitmap 未抛错则视为成功。 */
    private fun verifyApplied(context: Context, which: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true
        return try {
            val id = WallpaperManager.getInstance(context.applicationContext).getWallpaperId(which)
            if (id == -1) {
                Log.w(TAG, "getWallpaperId=-1 which=$which; assuming apply ok")
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "verifyApplied skipped which=$which: ${e.message}")
            true
        }
    }

    private fun copyForWallpaperApply(source: Bitmap): Bitmap? {
        if (source.isRecycled) return null
        return source.copy(Bitmap.Config.ARGB_8888, false)
    }
}
