package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.work.Data
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

object WallpaperJobRunner {

    private const val TAG = "WallpaperJobRunner"
    private const val SEARCH_TIMEOUT_HOME_MS = 30_000L
    private const val SEARCH_TIMEOUT_LOCK_MS = 30_000L

    suspend fun run(
        context: Context,
        styleValue: Int,
        strictTags: Array<String>,
        softTags: Array<String>,
        homeState: Int,
        lockState: Int,
        r18Mode: Int,
        isUrgent: Boolean,
        bufferSlot: String,
        recentUrls: Set<String>,
        downloadBitmap: suspend (String) -> Bitmap?,
        canPersist: () -> Boolean = { true },
        onPhase: suspend (String) -> Unit = {},
    ): WallpaperJobOutcome = withContext(Dispatchers.IO) {
        val targetFilename = when {
            isUrgent -> WallpaperFiles.HOME
            bufferSlot == "b" -> WallpaperFiles.BUFFER_B
            else -> WallpaperFiles.BUFFER_A
        }
        val sync = WallpaperApplier.isSyncMode(homeState, lockState)
        val dual = WallpaperTargetMode.isDualMode(homeState, lockState)
        val prefs = WallpaperPrefs.prefs(context)
        val homeRequired = WallpaperTargetMode.homeRequired(homeState)

        val searchCtx = SetuSearchEngine.Context(
            styleValue = styleValue,
            strictTags = strictTags,
            softTags = softTags,
            recentUrls = recentUrls,
        )

        var homeUrl = ""
        if (homeRequired) {
            homeUrl = try {
                withTimeout(SEARCH_TIMEOUT_HOME_MS) {
                    SetuSearchEngine.search(context, searchCtx, r18Mode)
                }
            } catch (_: TimeoutCancellationException) {
                Log.e(TAG, "Setu search (home) timed out")
                ""
            } catch (e: CancellationException) {
                throw e
            }
            coroutineContext.ensureActive()
            if (homeUrl.isEmpty()) {
                Log.e(TAG, "Setu search returned no URL")
                return@withContext WallpaperJobOutcome.searchFailed()
            }
        } else if (lockState > 0) {
            homeUrl = try {
                withTimeout(SEARCH_TIMEOUT_HOME_MS) {
                    SetuSearchEngine.search(context, searchCtx, r18Mode)
                }
            } catch (_: TimeoutCancellationException) {
                Log.e(TAG, "Setu search (lock-only) timed out")
                ""
            } catch (e: CancellationException) {
                throw e
            }
            coroutineContext.ensureActive()
            if (homeUrl.isEmpty()) {
                Log.e(TAG, "Setu search (lock-only) returned no URL")
                return@withContext WallpaperJobOutcome.searchFailed()
            }
        } else {
            return@withContext WallpaperJobOutcome(ok = true)
        }

        val needsDualSearch = WallpaperPipeline.needsDualSearch(isUrgent, homeState, lockState)
        var lockFetch = LockFetch()
        val homeBitmap =
            if (needsDualSearch) {
                val (home, lock) =
                    coroutineScope {
                        val homeDeferred = async { downloadBitmap(homeUrl) }
                        val lockDeferred =
                            async {
                                val (url, searchFailed) =
                                    resolveIndependentLockUrl(context, searchCtx, r18Mode, homeUrl)
                                if (searchFailed || url.isEmpty()) {
                                    LockFetch(url = url, searchFailed = true)
                                } else {
                                    val bitmap = downloadBitmap(url)
                                    LockFetch(
                                        url = url,
                                        bitmap = bitmap,
                                        downloadFailed = bitmap == null,
                                    )
                                }
                            }
                        homeDeferred.await() to lockDeferred.await()
                    }
                lockFetch = lock
                if (home == null) {
                    lock.bitmap?.takeIf { !it.isRecycled }?.recycle()
                    return@withContext WallpaperJobOutcome.downloadFailed()
                }
                home
            } else {
                downloadBitmap(homeUrl)
                    ?: return@withContext WallpaperJobOutcome.downloadFailed()
            }

        val lockUrl = lockFetch.url
        val lockSearchFailed = lockFetch.searchFailed

        onPhase(WallpaperWorker.PHASE_PROCESSING)
        val processedImage = ImageProcessor.centerCrop(context, homeBitmap, recycleSource = true)
        val processedHome =
            if (homeRequired) {
                processedImage
            } else {
                processedImage // placeholder for lock-only sync; not saved to HOME
            }
        var lockBitmapForApply: Bitmap? = null
        var lockDownloadFailed = lockFetch.downloadFailed
        if (needsDualSearch) {
            if (homeRequired) {
                lockFetch.bitmap?.let { lockBmp ->
                    lockBitmapForApply = ImageProcessor.centerCrop(context, lockBmp, recycleSource = true)
                }
            } else {
                lockBitmapForApply = processedImage
            }
        }

        suspend fun persistAndApply(): WallpaperJobOutcome {
            onPhase(if (isUrgent) WallpaperWorker.PHASE_APPLYING else WallpaperWorker.PHASE_SAVING)
            if (!canPersist()) {
                Log.d(TAG, "Job superseded by newer settings or a manual refresh")
                return WallpaperJobOutcome.superseded()
            }
            if (isUrgent) {
                WallpaperHistory.backup(context)
            }

            if (!isUrgent) {
                val otherSlot = if (bufferSlot == "b") "a" else "b"
                val otherUrl = WallpaperPrefs.readBufferSourceUrl(prefs, otherSlot)
                if (otherUrl != null && WallpaperImageIdentity.isSameImage(homeUrl, otherUrl)) {
                    Log.d(TAG, "Prefetch duplicate of slot=$otherSlot; retrying with updated recent set")
                    return WallpaperJobOutcome.retryableNoMatch()
                }
                // A prefetch is never the current wallpaper. Lock-only mode uses the same A/B
                // prepared queue and promotes to LOCK only when a consumer actually applies it.
                WallpaperFiles.saveBitmapSafely(context, processedHome, targetFilename)
                if (!canPersist()) {
                    WallpaperFiles.bufferFile(context, bufferSlot).delete()
                    WallpaperPrefs.clearBufferSourceUrl(prefs, bufferSlot)
                    return WallpaperJobOutcome.superseded()
                }
                val fingerprint =
                    WallpaperPrefs.prefetchSnapshotFingerprint(
                        styleValue = styleValue,
                        r18Mode = r18Mode,
                        homeState = homeState,
                        lockState = lockState,
                        strictTags = strictTags,
                        softTags = softTags,
                    )
                WallpaperPrefs.saveBufferSourceUrl(prefs, bufferSlot, homeUrl, fingerprint)
                if (!canPersist()) {
                    WallpaperFiles.bufferFile(context, bufferSlot).delete()
                    WallpaperPrefs.clearBufferSourceUrl(prefs, bufferSlot)
                    return WallpaperJobOutcome.superseded()
                }
                WallpaperPrefs.appendRecentFetchedUrl(prefs, homeUrl)
                return WallpaperJobOutcome(ok = true)
            }

            if (!canPersist()) {
                Log.d(TAG, "Job settings changed before system apply")
                return WallpaperJobOutcome.superseded()
            }
            if (dual && lockBitmapForApply == null) {
                Log.e(TAG, "Dual mode required but no lock bitmap; aborting without saving files")
                return WallpaperJobOutcome(
                    ok = false,
                    applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                    lockSearchFailed = lockSearchFailed,
                    lockDownloadFailed = lockDownloadFailed,
                )
            }

            val applyResult = WallpaperApplier.applyForStates(
                context = context,
                homeBitmap = processedHome,
                homeState = homeState,
                lockState = lockState,
                lockBitmap = lockBitmapForApply,
            )

            val ok = WallpaperPipeline.evaluateJobOk(
                homeState = homeState,
                lockState = lockState,
                homeRequired = homeRequired,
                applyResult = applyResult,
                lockSearchFailed = lockSearchFailed,
                lockDownloadFailed = lockDownloadFailed,
            )
            if (!canPersist()) {
                Log.d(TAG, "Job settings changed before local persistence")
                return WallpaperJobOutcome.superseded()
            }

            fun persistHomeFiles() {
                if (homeRequired) {
                    WallpaperFiles.saveBitmapSafely(context, processedHome, targetFilename)
                    WallpaperPrefs.saveHomeSourceUrl(prefs, homeUrl)
                    WallpaperPrefs.appendRecentFetchedUrl(prefs, homeUrl)
                } else if (lockState > 0) {
                    WallpaperFiles.saveBitmapSafely(context, processedHome, WallpaperFiles.LOCK)
                }
            }

            fun persistLockFiles() {
                if (sync && lockState > 0) {
                    WallpaperFiles.saveBitmapSafely(context, processedHome, WallpaperFiles.LOCK)
                }
                lockBitmapForApply?.let { processedLock ->
                    WallpaperFiles.saveBitmapSafely(context, processedLock, WallpaperFiles.LOCK)
                }
                if (lockUrl.isNotEmpty()) {
                    WallpaperPrefs.appendRecentFetchedUrl(prefs, lockUrl)
                }
            }

            if (!ok) {
                Log.e(TAG, "Wallpaper apply incomplete home=${applyResult.homeOk} lock=${applyResult.lockOk}")
                if (applyResult.homeOk) {
                    // The old lock file belongs to the previous Home/Lock pair. Keeping it would
                    // make the new partial pair look complete and suppress the complement job.
                    if (WallpaperPipeline.shouldInvalidateStoredLock(homeState, lockState, applyResult)) {
                        WallpaperFiles.lockFile(context).delete()
                    }
                    persistHomeFiles()
                    WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, applyResult)
                }
                return WallpaperJobOutcome(
                    ok = false,
                    applyResult = applyResult,
                    lockSearchFailed = lockSearchFailed,
                    lockDownloadFailed = lockDownloadFailed,
                )
            }

            persistHomeFiles()
            persistLockFiles()

            WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, applyResult)
            WallpaperPrefs.clearDualComplementCooldown(prefs)

            return WallpaperJobOutcome(
                ok = true,
                applyResult = applyResult,
                lockSearchFailed = lockSearchFailed,
                lockDownloadFailed = lockDownloadFailed,
            )
        }

        try {
            return@withContext WallpaperWriteGuard.withWriteLock { persistAndApply() }
        } finally {
            processedHome.takeIf { !it.isRecycled }?.recycle()
            lockBitmapForApply
                ?.takeIf { it !== processedHome && !it.isRecycled }
                ?.recycle()
        }
    }

    private data class LockFetch(
        val url: String = "",
        val searchFailed: Boolean = false,
        val bitmap: Bitmap? = null,
        val downloadFailed: Boolean = false,
    )

    /**
     * 粉蓝/蓝粉且主屏文件已存在：只搜索/下载锁屏图，保留当前主屏，并写入系统。
     */
    suspend fun runLockComplement(
        context: Context,
        styleValue: Int,
        strictTags: Array<String>,
        softTags: Array<String>,
        homeState: Int,
        lockState: Int,
        r18Mode: Int,
        downloadBitmap: suspend (String) -> Bitmap?,
        canPersist: () -> Boolean = { true },
    ): WallpaperJobOutcome = withContext(Dispatchers.IO) {
        if (!canPersist()) {
            return@withContext WallpaperJobOutcome.superseded()
        }
        if (!WallpaperTargetMode.isDualMode(homeState, lockState)) {
            return@withContext WallpaperJobOutcome(ok = true)
        }
        if (WallpaperFiles.isDualWallpaperComplete(context)) {
            return@withContext WallpaperJobOutcome(ok = true)
        }
        if (!WallpaperFiles.hasHomeWallpaper(context)) {
            return@withContext WallpaperJobOutcome.searchFailed()
        }

        val prefs = WallpaperPrefs.prefs(context)
        val homeFile = WallpaperFiles.homeFile(context)
        val homeBitmap =
            BitmapFactory.decodeFile(homeFile.absolutePath)?.let {
                ImageProcessor.downscaleIfNeeded(it, ImageProcessor.maxDownloadDimension(context))
            } ?: return@withContext WallpaperJobOutcome.downloadFailed()

        val homeUrl = WallpaperPrefs.readHomeSourceUrl(prefs)
        if (homeUrl.isBlank()) {
            Log.w(TAG, "Complement: missing HOME_SOURCE_URL, lock dedupe may be weaker")
        }
        val searchCtx =
            SetuSearchEngine.Context(
                styleValue = styleValue,
                strictTags = strictTags,
                softTags = softTags,
                recentUrls = WallpaperPrefs.readRecentFetchedUrls(prefs),
            )
        val (lockUrl, lockSearchFailed) = resolveIndependentLockUrl(context, searchCtx, r18Mode, homeUrl)
        if (lockSearchFailed || lockUrl.isEmpty()) {
            homeBitmap.takeIf { !it.isRecycled }?.recycle()
            return@withContext WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                lockSearchFailed = true,
            )
        }

        val lockRaw = downloadBitmap(lockUrl)
        if (lockRaw == null) {
            homeBitmap.takeIf { !it.isRecycled }?.recycle()
            return@withContext WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                lockDownloadFailed = true,
            )
        }

        val lockBitmap = ImageProcessor.centerCrop(context, lockRaw, recycleSource = true)
        try {
            return@withContext WallpaperWriteGuard.withWriteLock {
                if (!canPersist()) {
                    return@withWriteLock WallpaperJobOutcome.superseded()
                }
                WallpaperHistory.backup(context)

                if (!canPersist()) {
                    return@withWriteLock WallpaperJobOutcome.superseded()
                }
                val applyResult =
                    WallpaperApplier.applyForStates(
                        context = context,
                        homeBitmap = homeBitmap,
                        homeState = homeState,
                        lockState = lockState,
                        lockBitmap = lockBitmap,
                    )
                val ok =
                    WallpaperPipeline.evaluateJobOk(
                        homeState = homeState,
                        lockState = lockState,
                        homeRequired = WallpaperTargetMode.homeRequired(homeState),
                        applyResult = applyResult,
                        lockSearchFailed = false,
                        lockDownloadFailed = false,
                    )
                if (!canPersist()) {
                    return@withWriteLock WallpaperJobOutcome.superseded()
                }
                if (!ok) {
                    return@withWriteLock WallpaperJobOutcome(ok = false, applyResult = applyResult)
                }

                WallpaperFiles.saveBitmapSafely(context, lockBitmap, WallpaperFiles.LOCK)
                WallpaperPrefs.appendRecentFetchedUrl(prefs, lockUrl)
                WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, applyResult)
                WallpaperPrefs.clearDualComplementCooldown(prefs)
                WallpaperJobOutcome(ok = true, applyResult = applyResult)
            }
        } finally {
            homeBitmap.takeIf { !it.isRecycled }?.recycle()
            lockBitmap.takeIf { !it.isRecycled }?.recycle()
        }
    }

    private suspend fun resolveIndependentLockUrl(
        context: Context,
        searchCtx: SetuSearchEngine.Context,
        r18Mode: Int,
        homeUrl: String,
    ): Pair<String, Boolean> {
        return try {
            withTimeout(SEARCH_TIMEOUT_LOCK_MS) {
                val lockUrl = SetuSearchEngine.searchDistinct(context, searchCtx, r18Mode, homeUrl)
                if (lockUrl.isEmpty() || WallpaperImageIdentity.isSameImage(lockUrl, homeUrl)) {
                    Log.w(TAG, "Independent lock: no distinct URL")
                    "" to true
                } else {
                    lockUrl to false
                }
            }
        } catch (_: TimeoutCancellationException) {
            Log.e(TAG, "Independent lock search timed out")
            "" to true
        } catch (e: CancellationException) {
            throw e
        }
    }
}

/** Worker 一次壁纸任务的完整结果。 */
data class WallpaperJobOutcome(
    val ok: Boolean,
    val applyResult: WallpaperApplyResult = WallpaperApplyResult(),
    val lockSearchFailed: Boolean = false,
    val lockDownloadFailed: Boolean = false,
    val superseded: Boolean = false,
    val failureKind: WallpaperFailureKind = WallpaperFailureKind.NONE,
    val retryRecommended: Boolean = false,
) {
    fun isPreApplyFailure(): Boolean = !ok && !applyResult.homeOk

    fun toWorkData(): Data =
        Data.Builder()
            .putBoolean(KEY_OK, ok)
            .putBoolean(KEY_HOME_OK, applyResult.homeOk)
            .putBoolean(KEY_LOCK_OK, applyResult.lockOk)
            .putBoolean(KEY_LOCK_SEARCH_FAILED, lockSearchFailed)
            .putBoolean(KEY_LOCK_DOWNLOAD_FAILED, lockDownloadFailed)
            .putBoolean(KEY_SUPERSEDED, superseded)
            .putString(KEY_FAILURE_KIND, failureKind.name)
            .putBoolean(KEY_RETRY_RECOMMENDED, retryRecommended)
            .build()

    companion object {
        const val KEY_OK = "OUTCOME_OK"
        const val KEY_HOME_OK = "HOME_OK"
        const val KEY_LOCK_OK = "LOCK_OK"
        const val KEY_LOCK_SEARCH_FAILED = "LOCK_SEARCH_FAILED"
        const val KEY_LOCK_DOWNLOAD_FAILED = "LOCK_DOWNLOAD_FAILED"
        const val KEY_SUPERSEDED = "SUPERSEDED"
        const val KEY_FAILURE_KIND = "FAILURE_KIND"
        const val KEY_RETRY_RECOMMENDED = "RETRY_RECOMMENDED"

        fun searchFailed(): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                failureKind = WallpaperFailureKind.NO_MATCH,
            )

        fun downloadFailed(): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                failureKind = WallpaperFailureKind.DOWNLOAD,
            )

        fun networkUnavailable(): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                failureKind = WallpaperFailureKind.NETWORK,
            )

        fun retryableNoMatch(): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                failureKind = WallpaperFailureKind.NO_MATCH,
                retryRecommended = true,
            )

        fun superseded(): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = true,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                superseded = true,
            )

        fun fromWorkData(data: Data): WallpaperJobOutcome {
            val ok = data.getBoolean(KEY_OK, false)
            val defaultHomeOk = if (ok) true else false
            return WallpaperJobOutcome(
                ok = ok,
                applyResult = WallpaperApplyResult(
                    homeOk = data.getBoolean(KEY_HOME_OK, defaultHomeOk),
                    lockOk = data.getBoolean(KEY_LOCK_OK, defaultHomeOk),
                ),
                lockSearchFailed = data.getBoolean(KEY_LOCK_SEARCH_FAILED, false),
                lockDownloadFailed = data.getBoolean(KEY_LOCK_DOWNLOAD_FAILED, false),
                superseded = data.getBoolean(KEY_SUPERSEDED, false),
                failureKind =
                    data.getString(KEY_FAILURE_KIND)?.let { raw ->
                        runCatching { WallpaperFailureKind.valueOf(raw) }.getOrNull()
                    } ?: WallpaperFailureKind.NONE,
                retryRecommended = data.getBoolean(KEY_RETRY_RECOMMENDED, false),
            )
        }
    }
}

enum class WallpaperFailureKind {
    NONE,
    NO_MATCH,
    DOWNLOAD,
    NETWORK,
}
