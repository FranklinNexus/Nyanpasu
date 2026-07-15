package com.kuroshimira.nyanpasu.work
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.ImageUrlFallback
import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.network.NetworkEnvironment
import com.kuroshimira.nyanpasu.network.NetworkImageLoader
import com.kuroshimira.nyanpasu.network.NetworkStatus
import com.kuroshimira.nyanpasu.schedule.AutoUpdateNotifier
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class WallpaperWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val DOWNLOAD_TOTAL_TIMEOUT_MS = 40_000L
        private const val DOWNLOAD_CANDIDATE_TIMEOUT_MS = 13_000L
        private const val MAX_DOWNLOAD_CANDIDATES = 3
        private const val TAG = "WallpaperWorker"
        const val PROGRESS_PHASE = "PROGRESS_PHASE"
        const val PHASE_SEARCHING = "SEARCHING"
        const val PHASE_DOWNLOADING = "DOWNLOADING"
        const val PHASE_PROCESSING = "PROCESSING"
        const val PHASE_APPLYING = "APPLYING"
        const val PHASE_SAVING = "SAVING"

        @Volatile
        private var imageLoaderInstance: ImageLoader? = null

        private fun imageLoader(context: Context): ImageLoader {
            return imageLoaderInstance ?: synchronized(this) {
                imageLoaderInstance ?:
                    NetworkImageLoader.forApp(context.applicationContext).also { imageLoaderInstance = it }
            }
        }

        internal fun shouldCompleteSuccessfully(
            outcomeOk: Boolean,
            periodic: Boolean,
            dailyChain: Boolean,
        ): Boolean = outcomeOk || periodic || dailyChain

        internal fun isLegacyPeriodicWorker(workerTags: Set<String>): Boolean =
            workerTags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC)

        internal fun shouldPersistUrgentSnapshot(
            expectedFingerprint: String,
            currentFingerprint: String,
            manualGenerationAtStart: Long,
            currentManualGeneration: Long,
        ): Boolean =
            expectedFingerprint.isNotEmpty() &&
                expectedFingerprint == currentFingerprint &&
                manualGenerationAtStart == currentManualGeneration

        internal fun shouldPersistComplementSnapshot(
            settingsSnapshotValid: Boolean,
            expectedSourceUrl: String,
            currentSourceUrl: String,
            expectedLength: Long,
            currentLength: Long,
            expectedLastModified: Long,
            currentLastModified: Long,
        ): Boolean =
            settingsSnapshotValid &&
                expectedLength > 0L &&
                expectedSourceUrl == currentSourceUrl &&
                expectedLength == currentLength &&
                expectedLastModified == currentLastModified
    }

    override suspend fun doWork(): Result {
        val isAuto = inputData.getBoolean("IS_AUTO", false)
        val isUrgent = inputData.getBoolean("IS_URGENT", false)
        val bufferSlot = inputData.getString("BUFFER_SLOT") ?: "a"

        val prefs = WallpaperPrefs.prefs(applicationContext)
        val manualGenerationAtStart = WallpaperPrefs.readManualRefreshGeneration(prefs)
        if (isAuto && !WallpaperPrefs.isAutoUpdateEnabled(prefs)) {
            Log.d(TAG, "Skipped: auto update disabled")
            return Result.success()
        }
        val expectedScheduleIndex = inputData.getInt(AutoWallpaperTickWorker.INPUT_SCHEDULE_INDEX, -1)
        val expectedScheduleGeneration = inputData.getLong(AutoWallpaperTickWorker.INPUT_SCHEDULE_GENERATION, -1L)
        if (isAuto && expectedScheduleIndex > 0 &&
            !AutoWallpaperTickWorker.isCurrentSchedule(
                expectedScheduleIndex = expectedScheduleIndex,
                expectedScheduleGeneration = expectedScheduleGeneration,
                currentScheduleIndex = WallpaperPrefs.readScheduleIndex(prefs),
                currentScheduleGeneration = WallpaperPrefs.readAutoScheduleGeneration(prefs),
            )
        ) {
            Log.d(TAG, "Skipped: periodic apply belongs to an obsolete schedule")
            return Result.success()
        }

        val params = resolveParams(isAuto, isUrgent, prefs)
        val urgentSnapshotFingerprint =
            if (isUrgent) {
                params.snapshotFingerprint()
            } else {
                null
            }

        if (!isAuto && !isUrgent && !WallpaperPrefs.canApplyWallpaper(prefs)) {
            Log.w(TAG, "Skipped prefetch: Home and Lock both off")
            return Result.success()
        }

        if ((isAuto || isUrgent) && !WallpaperPrefs.canApplyWallpaper(prefs)) {
            Log.w(TAG, "Skipped: Home and Lock both off")
            return Result.success()
        }

        val complementLock = inputData.getBoolean("COMPLEMENT_LOCK_ONLY", false)
        if (complementLock) {
            if (WallpaperFiles.isDualWallpaperComplete(applicationContext)) {
                Log.d(TAG, "Complement skipped: dual wallpaper already complete")
                return Result.success()
            }
            if (!NetworkStatus.shouldAttemptNetworkWork(applicationContext)) {
                Log.w(TAG, "Complement skipped: no usable network")
                return Result.failure(WallpaperJobOutcome.networkUnavailable().toWorkData())
            }
            if (WallpaperWriteGuard.isWriteInProgress()) {
                return Result.retry()
            }
            return try {
                val complementParams = resolveParams(isAuto = false, isUrgent = true, prefs)
                val complementSnapshotFingerprint = complementParams.snapshotFingerprint()
                val complementHomeFile = WallpaperFiles.homeFile(applicationContext)
                val complementHomeSourceUrl = WallpaperPrefs.readHomeSourceUrl(prefs)
                val complementHomeLength = complementHomeFile.length()
                val complementHomeLastModified = complementHomeFile.lastModified()
                val outcome =
                    WallpaperJobRunner.runLockComplement(
                        context = applicationContext,
                        styleValue = complementParams.styleValue,
                        strictTags = complementParams.strictTags,
                        softTags = complementParams.softTags,
                        homeState = complementParams.homeState,
                        lockState = complementParams.lockState,
                        r18Mode = complementParams.r18Mode,
                        downloadBitmap = { url -> downloadBitmap(imageLoader(applicationContext), url) },
                        canPersist = {
                            shouldPersistComplementSnapshot(
                                settingsSnapshotValid =
                                    shouldPersistUrgentSnapshot(
                                        expectedFingerprint = complementSnapshotFingerprint,
                                        currentFingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
                                        manualGenerationAtStart = manualGenerationAtStart,
                                        currentManualGeneration = WallpaperPrefs.readManualRefreshGeneration(prefs),
                                    ),
                                expectedSourceUrl = complementHomeSourceUrl,
                                currentSourceUrl = WallpaperPrefs.readHomeSourceUrl(prefs),
                                expectedLength = complementHomeLength,
                                currentLength = complementHomeFile.length(),
                                expectedLastModified = complementHomeLastModified,
                                currentLastModified = complementHomeFile.lastModified(),
                            )
                        },
                    )
                if (outcome.ok) Result.success(outcome.toWorkData()) else Result.failure(outcome.toWorkData())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Complement worker failed", e)
                Result.failure(WallpaperJobOutcome.downloadFailed().toWorkData())
            }
        }

        // 手动请求代表用户刚刚主动换过图，本轮自动任务视为已满足，直接进入下一周期。
        if (isAuto && isManualApplyBlockingAuto(prefs)) {
            return completeAutoSuperseded()
        }

        val canConsumePrepared =
            isUrgent &&
                (isAuto || tags.contains(WallpaperWorkNames.TAG_MANUAL_REFRESH))
        if (canConsumePrepared) {
            setProgress(workDataOf(PROGRESS_PHASE to PHASE_APPLYING))
            val preparedOutcome =
                try {
                    PreparedWallpaperApplier.tryApply(context = applicationContext) {
                        shouldPersistUrgentSnapshot(
                            expectedFingerprint = urgentSnapshotFingerprint.orEmpty(),
                            currentFingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
                            manualGenerationAtStart = manualGenerationAtStart,
                            currentManualGeneration = WallpaperPrefs.readManualRefreshGeneration(prefs),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Prepared wallpaper apply failed; continuing with network path", e)
                    null
                }
            preparedOutcome?.let { outcome ->
                val output = outcome.toWorkData()
                Log.d(TAG, "Prepared wallpaper consumed; network cold path skipped")
                if (isAuto) {
                    AutoUpdateNotifier.showJobResult(applicationContext, outcome)
                    AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
                }
                if (outcome.ok) BackgroundPrefetchScheduler.refillEmpty(applicationContext)
                return resultForCompletedOutcome(outcome, output)
            }
        }

        if (isAuto && WallpaperPrefs.readManualRefreshGeneration(prefs) != manualGenerationAtStart) {
            return completeAutoSuperseded()
        }

        if (isUrgent && isAuto && shouldDeferAutoApply()) {
            Log.d(TAG, "Another apply work active, defer auto")
            if (isDailyChainAutoRun() || isPeriodicAutoRun()) {
                return completeScheduledTickWithoutApply()
            }
            return Result.retry()
        }

        if ((isAuto || isUrgent) && !NetworkStatus.shouldAttemptNetworkWork(applicationContext)) {
            Log.w(TAG, "Skipped: no usable network")
            if (isAuto) {
                AutoUpdateNotifier.recordFailure(applicationContext)
                if (isDailyChainAutoRun() || isPeriodicAutoRun()) {
                    return completeScheduledTickWithoutApply(
                        WallpaperJobOutcome.networkUnavailable().toWorkData(),
                    )
                }
                return Result.retry()
            }
            return Result.failure(WallpaperJobOutcome.networkUnavailable().toWorkData())
        }

        if (!isAuto && !isUrgent && isPrefetchSnapshotStale(prefs)) {
            Log.d(TAG, "Prefetch snapshot stale, skipping")
            return Result.success()
        }

        return try {
            setProgress(workDataOf(PROGRESS_PHASE to PHASE_SEARCHING))
            val outcome = WallpaperJobRunner.run(
                context = applicationContext,
                styleValue = params.styleValue,
                strictTags = params.strictTags,
                softTags = params.softTags,
                homeState = params.homeState,
                lockState = params.lockState,
                r18Mode = params.r18Mode,
                isUrgent = isUrgent,
                bufferSlot = bufferSlot,
                recentUrls = WallpaperPrefs.recentUrlsForDedup(prefs),
                downloadBitmap = { url -> downloadBitmap(imageLoader(applicationContext), url) },
                canPersist = {
                    if (isUrgent) {
                        shouldPersistUrgentSnapshot(
                            expectedFingerprint = urgentSnapshotFingerprint.orEmpty(),
                            currentFingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
                            manualGenerationAtStart = manualGenerationAtStart,
                            currentManualGeneration = WallpaperPrefs.readManualRefreshGeneration(prefs),
                        )
                    } else {
                        !isPrefetchSnapshotStale(prefs)
                    }
                },
                onPhase = { phase -> setProgress(workDataOf(PROGRESS_PHASE to phase)) },
            )
            val output = outcome.toWorkData()
            if (outcome.retryRecommended) {
                if (isAuto && (isDailyChainAutoRun() || isPeriodicAutoRun())) {
                    AutoUpdateNotifier.showJobResult(applicationContext, outcome)
                    return completeScheduledTickWithoutApply(output)
                }
                return Result.retry()
            }
            if (outcome.superseded) {
                return if (isAuto) completeAutoSuperseded(output) else Result.success(output)
            }
            if (isAuto) {
                AutoUpdateNotifier.showJobResult(applicationContext, outcome)
                AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
            }
            if (outcome.ok && isUrgent) {
                BackgroundPrefetchScheduler.refillEmpty(applicationContext)
            }
            resultForCompletedOutcome(outcome, output)
        } catch (e: CancellationException) {
            Log.d(TAG, "Worker cancelled")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Worker failed", e)
            if (isAuto) {
                AutoUpdateNotifier.showFailure(applicationContext)
                AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
            }
            val failure = WallpaperJobOutcome.downloadFailed()
            resultForCompletedOutcome(failure, failure.toWorkData())
        }
    }

    private data class JobParams(
        val styleValue: Int,
        val strictTags: Array<String>,
        val softTags: Array<String>,
        val homeState: Int,
        val lockState: Int,
        val r18Mode: Int,
    )

    private fun JobParams.snapshotFingerprint(): String =
        WallpaperPrefs.prefetchSnapshotFingerprint(
            styleValue = styleValue,
            r18Mode = r18Mode,
            homeState = homeState,
            lockState = lockState,
            strictTags = strictTags,
            softTags = softTags,
        )

    /** 自动 / 手动 urgent 均读最新 Prefs；仅预取槽任务用 InputData 快照。 */
    private fun resolveParams(isAuto: Boolean, isUrgent: Boolean, prefs: android.content.SharedPreferences): JobParams {
        if (isAuto || isUrgent) {
            val (strict, soft) = WallpaperPrefs.readTags(prefs)
            return JobParams(
                styleValue = prefs.getInt(WallpaperPrefs.KEY_STYLE, WallpaperPrefs.DEFAULT_STYLE),
                strictTags = strict,
                softTags = soft,
                homeState = prefs.getInt(WallpaperPrefs.KEY_HOME_STATE, 1),
                lockState = prefs.getInt(WallpaperPrefs.KEY_LOCK_STATE, 0),
                r18Mode = prefs.getInt(WallpaperPrefs.KEY_R18_MODE, 0),
            )
        }
        return JobParams(
            styleValue = inputData.getInt("STYLE_VALUE", WallpaperPrefs.DEFAULT_STYLE),
            strictTags = inputData.getStringArray("STRICT_TAGS") ?: emptyArray(),
            softTags = inputData.getStringArray("SOFT_TAGS") ?: emptyArray(),
            homeState = inputData.getInt("HOME_STATE", 1),
            lockState = inputData.getInt("LOCK_STATE", 0),
            r18Mode = inputData.getInt("R18_MODE", 0),
        )
    }

    /** 预取任务入队后偏好变更时，跳过写入避免覆盖新槽位。 */
    private fun isPrefetchSnapshotStale(prefs: android.content.SharedPreferences): Boolean {
        val expected = inputData.getString("PREFETCH_FINGERPRINT") ?: return false
        if (expected.isEmpty()) return false
        return expected != WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
    }

    private fun isPeriodicAutoRun(): Boolean =
        isLegacyPeriodicWorker(tags)

    private fun isDailyChainAutoRun(): Boolean =
        tags.contains(WallpaperWorkNames.TAG_DAILY_CHAIN)

    private suspend fun workInfosFor(uniqueName: String): List<WorkInfo> =
        withContext(Dispatchers.IO) {
            WorkManager.getInstance(applicationContext)
                .getWorkInfosForUniqueWork(uniqueName)
                .get()
        }

    private suspend fun isManualApplyBlockingAuto(
        prefs: android.content.SharedPreferences,
    ): Boolean {
        val infos = workInfosFor(WallpaperWorkNames.APPLY_URGENT)
        val activeId =
            WallpaperPrefs.readActiveManualWorkId(prefs)
                ?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
        return WallpaperWorkNames.isManualApplyBlockingAuto(
            infos = infos,
            activeManualId = activeId,
            activeManualIsStale = WallpaperPrefs.isActiveManualWorkStale(prefs),
        )
    }

    /** 自动 apply 只让位给真正 RUNNING 的写入；退避中的 ENQUEUED 任务不能锁死后续周期。 */
    private suspend fun shouldDeferAutoApply(): Boolean {
        if (WallpaperWriteGuard.isWriteInProgress()) return true
        val autoQueues =
            listOf(
                WallpaperWorkNames.APPLY_AUTO,
                WallpaperWorkNames.APPLY_PERIODIC,
                WallpaperWorkNames.AUTO_DAILY_CHAIN,
            )
        return autoQueues.any { uniqueName ->
            WallpaperWorkNames.isOtherApplyRunning(workInfosFor(uniqueName), excludeId = id)
        }
    }

    private fun completeAutoSuperseded(output: androidx.work.Data = androidx.work.Data.EMPTY): Result {
        Log.d(TAG, "Auto apply superseded by manual refresh")
        AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
        return Result.success(output)
    }

    private fun completeScheduledTickWithoutApply(
        output: androidx.work.Data = androidx.work.Data.EMPTY,
    ): Result {
        AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
        return Result.success(output)
    }

    /** Periodic/Daily workers must stay schedulable after an ordinary job failure. */
    private fun resultForCompletedOutcome(
        outcome: WallpaperJobOutcome,
        output: androidx.work.Data,
    ): Result =
        if (shouldCompleteSuccessfully(outcome.ok, isPeriodicAutoRun(), isDailyChainAutoRun())) {
            Result.success(output)
        } else {
            Result.failure(output)
        }

    private suspend fun downloadBitmap(loader: ImageLoader, url: String): Bitmap? {
        setProgress(workDataOf(PROGRESS_PHASE to PHASE_DOWNLOADING))
        return withTimeoutOrNull(DOWNLOAD_TOTAL_TIMEOUT_MS) {
            downloadBitmapWithinBudget(loader, url)
        }.also {
            if (it == null) Log.e(TAG, "download failed or timed out after ${DOWNLOAD_TOTAL_TIMEOUT_MS}ms")
        }
    }

    private suspend fun downloadBitmapWithinBudget(loader: ImageLoader, url: String): Bitmap? {
        val route = NetworkEnvironment.classify(applicationContext)
        val candidates =
            ImageUrlFallback.candidates(
                url,
                preferPixivProxyFirst = NetworkEnvironment.preferPixivMirrorFirst(route),
                maxCandidates = MAX_DOWNLOAD_CANDIDATES,
            )
        if (candidates.isEmpty()) {
            Log.e(TAG, "download blocked: no allowed candidates")
            return null
        }
        val maxDim = ImageProcessor.maxDownloadDimension(applicationContext)
        for (candidate in candidates) {
            val host = AppHttpClient.requestHost(candidate)
            val startedAt = System.nanoTime()
            val bitmap = withTimeoutOrNull(DOWNLOAD_CANDIDATE_TIMEOUT_MS) {
                downloadViaCoil(loader, candidate, maxDim)
            }
            EndpointHealthTracker.record(
                candidate,
                success = bitmap != null,
                elapsedMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L),
            )
            bitmap?.let {
                Log.d(TAG, "download ok via coil host=$host")
                return it
            }
            Log.w(TAG, "download candidate failed host=$host")
        }
        Log.e(TAG, "download gave up after ${candidates.size} candidate(s)")
        return null
    }

    private suspend fun downloadViaCoil(loader: ImageLoader, url: String, maxDim: Int): Bitmap? {
        return try {
            val request =
                ImageRequest.Builder(applicationContext)
                    .data(url)
                    .size(maxDim)
                    .allowHardware(false)
                    // The worker owns and recycles this bitmap after processing.
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()
            when (val outcome = loader.execute(request)) {
                is SuccessResult -> {
                    (outcome.drawable as? BitmapDrawable)?.bitmap
                }
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                TAG,
                "coil download failed host=${AppHttpClient.requestHost(url)} " +
                    "type=${e.javaClass.simpleName}",
            )
            null
        }
    }

}
