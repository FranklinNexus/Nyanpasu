package com.kuroshimira.nyanpasu.work
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.ImageUrlFallback
import com.kuroshimira.nyanpasu.network.MissingArtworkWindow
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.network.NetworkEnvironment
import com.kuroshimira.nyanpasu.network.NetworkImageLoader
import com.kuroshimira.nyanpasu.network.NetworkStatus
import com.kuroshimira.nyanpasu.search.InteractiveSourceSearch
import com.kuroshimira.nyanpasu.network.BundledArtwork
import com.kuroshimira.nyanpasu.schedule.AutoUpdateNotifier
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory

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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class WallpaperWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val DOWNLOAD_TOTAL_TIMEOUT_MS = 40_000L
        private const val DOWNLOAD_CANDIDATE_TIMEOUT_MS = 13_000L
        private const val MAX_DOWNLOAD_CANDIDATES = 3
        private const val MAX_PERIODIC_TRANSFER_RETRIES = 2
        internal const val INPUT_PERIODIC_FINGERPRINT = "PERIODIC_FINGERPRINT"
        internal const val INPUT_PERIODIC_MANUAL_GENERATION = "PERIODIC_MANUAL_GENERATION"
        private const val TAG = "WallpaperWorker"
        const val PROGRESS_PHASE = "PROGRESS_PHASE"
        const val PROGRESS_PREVIEW_URL = "PROGRESS_PREVIEW_URL"
        const val PROGRESS_PREVIEW_GENERATION = "PROGRESS_PREVIEW_GENERATION"
        const val PROGRESS_PREVIEW_FINGERPRINT = "PROGRESS_PREVIEW_FINGERPRINT"
        const val PHASE_SEARCHING = "SEARCHING"
        const val PHASE_DOWNLOADING = "DOWNLOADING"
        const val PHASE_PROCESSING = "PROCESSING"
        const val PHASE_APPLYING = "APPLYING"
        const val PHASE_SAVING = "SAVING"

        @Volatile
        private var imageLoaderInstance: ImageLoader? = null

        internal fun imageLoader(context: Context): ImageLoader {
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

        internal fun shouldRetryPeriodicTransfer(outcome: WallpaperJobOutcome, runAttemptCount: Int): Boolean =
            runAttemptCount < MAX_PERIODIC_TRANSFER_RETRIES &&
                !outcome.ok && !outcome.superseded && !outcome.applyResult.homeOk && !outcome.applyResult.lockOk &&
                when (outcome.failureKind) {
                    WallpaperFailureKind.NETWORK, WallpaperFailureKind.DOWNLOAD, WallpaperFailureKind.TIMEOUT -> true
                    WallpaperFailureKind.NO_MATCH -> outcome.retryRecommended
                    else -> false
                }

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
        val manual = isUrgent && !isAuto && WallpaperWorkNames.TAG_MANUAL_REFRESH in tags
        val startedAt = android.os.SystemClock.elapsedRealtime()
        fun trace(event: String) {
            if (manual) Log.println(Log.INFO, "NyanpasuRefresh", "$event elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
        }
        trace("start")

        val prefs = WallpaperPrefs.prefs(applicationContext)
        val manualGenerationAtStart = WallpaperPrefs.readManualRefreshGeneration(prefs)
        if (isAuto && !WallpaperPrefs.isAutoUpdateEnabled(prefs)) {
            Log.d(TAG, "Skipped: auto update disabled")
            return Result.success()
        }
        val expectedScheduleIndex = inputData.getInt(AutoWallpaperTickWorker.INPUT_SCHEDULE_INDEX, -1)
        val expectedScheduleGeneration = inputData.getLong(AutoWallpaperTickWorker.INPUT_SCHEDULE_GENERATION, -1L)
        val periodicApply = isAuto && tags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY)
        val requestFingerprint = inputData.getString(INPUT_PERIODIC_FINGERPRINT)
        val requestManualGeneration = inputData.getLong(INPUT_PERIODIC_MANUAL_GENERATION, -1L)
        fun periodicRequestIsCurrent(): Boolean {
            if (!periodicApply) return true
            if (!WallpaperPrefs.isAutoUpdateEnabled(prefs) || !WallpaperPrefs.canApplyWallpaper(prefs) ||
                !AutoWallpaperTickWorker.isCurrentSchedule(
                    expectedScheduleIndex, expectedScheduleGeneration,
                    WallpaperPrefs.readScheduleIndex(prefs), WallpaperPrefs.readAutoScheduleGeneration(prefs),
                )
            ) return false
            // An apply queued by an older version may finish its first attempt, but cannot be retried.
            if (requestFingerprint == null) return runAttemptCount == 0
            return shouldPersistUrgentSnapshot(
                requestFingerprint, WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
                requestManualGeneration, WallpaperPrefs.readManualRefreshGeneration(prefs),
            )
        }
        if (!periodicRequestIsCurrent()) {
            Log.d(TAG, "Skipping superseded periodic apply")
            return Result.success()
        }

        // KEEP can retain this slot request throughout an outage. Capture its settings at
        // execution, then validate the same snapshot under the write lock before publication.
        val params = resolveParams(prefs)
        val snapshotFingerprint = params.snapshotFingerprint()
        val complementLock = inputData.getBoolean("COMPLEMENT_LOCK_ONLY", false)
        val isPrefetch = !isAuto && !isUrgent && !complementLock
        val eligibleReserve = InteractiveSourceSearch.permitsPortraitReserve(params.r18Mode, params.strictTags)
        val verifiedSources = manual || isPrefetch || isAuto
        val upgrades = java.util.concurrent.ConcurrentHashMap<String, WallpaperRenditions.Upgrade>()

        withContext(Dispatchers.IO) {
            WallpaperWriteGuard.withWriteLock { WallpaperHistory.importRetainedSeenPictures(applicationContext) }
        }

        if (isPrefetch) {
            if (!WallpaperPrefs.canApplyWallpaper(prefs) ||
                BackgroundPrefetchScheduler.isSlotReady(applicationContext, prefs, bufferSlot, snapshotFingerprint)
            ) return Result.success()
            if (!NetworkStatus.shouldAttemptNetworkWork(applicationContext)) return Result.retry()
        }

        if ((isAuto || isUrgent) && !WallpaperPrefs.canApplyWallpaper(prefs)) {
            Log.w(TAG, "Skipped: Home and Lock both off")
            return Result.success()
        }

        if (complementLock) {
            if (WallpaperFiles.isDualWallpaperComplete(applicationContext)) {
                Log.d(TAG, "Complement skipped: dual wallpaper already complete")
                return Result.success()
            }
            if (!eligibleReserve && !NetworkStatus.shouldAttemptNetworkWork(applicationContext)) {
                Log.w(TAG, "Complement skipped: no usable network")
                return Result.failure(WallpaperJobOutcome.networkUnavailable().toWorkData())
            }
            if (WallpaperWriteGuard.isWriteInProgress()) {
                return Result.retry()
            }
            return try {
                val complementParams = resolveParams(prefs)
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
                        downloadBitmap = { url -> downloadBitmap(imageLoader(applicationContext), url, manual = true) { upgrades[url] = it } },
                        upgradeFor = upgrades::get,
                        fetchOriginal = { SameArtworkUpgrade.fetch(applicationContext, it) },
                        interactive = true,
                        canReselect = { NetworkStatus.shouldAttemptNetworkWork(applicationContext) },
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
                when {
                    outcome.ok -> Result.success(outcome.toWorkData())
                    shouldRetryPeriodicTransfer(outcome, runAttemptCount) -> Result.retry()
                    else -> Result.failure(outcome.toWorkData())
                }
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
            var acceptedPreparedTarget: WallpaperApplyResult? = null
            val preparedOutcome =
                try {
                    PreparedWallpaperApplier.tryApply(
                        context = applicationContext,
                        applyWallpaper = { ctx, image, home, lock, independentLock ->
                            WallpaperApplier.applyForStates(ctx, image, home, lock, independentLock).also { result ->
                                if ((home > 0 && result.homeOk) || (lock > 0 && result.lockOk)) {
                                    acceptedPreparedTarget = result.acceptedTargets(home, lock)
                                }
                            }
                        },
                    ) {
                        periodicRequestIsCurrent() && shouldPersistUrgentSnapshot(
                            expectedFingerprint = snapshotFingerprint,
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
                trace("prepared ok=${outcome.ok} accepted=${outcome.hasAcceptedTarget}")
                val output = outcome.toWorkData()
                Log.d(TAG, "Prepared wallpaper consumed; network cold path skipped")
                if (isAuto) {
                    AutoUpdateNotifier.showJobResult(applicationContext, outcome)
                    AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
                }
                if (!outcome.superseded) BackgroundPrefetchScheduler.refillEmpty(applicationContext)
                return resultForCompletedOutcome(outcome, output)
            }
            // A prepared slot can be discarded after the OS accepted one target (or local saving failed).
            // Do not turn that partial write into a fresh network transfer and another periodic retry.
            acceptedPreparedTarget?.let { result ->
                val outcome = WallpaperJobOutcome.previewFailed(result)
                if (isAuto) {
                    AutoUpdateNotifier.showJobResult(applicationContext, outcome)
                    AutoWallpaperScheduler.onAutoWorkCompleted(applicationContext, tags)
                }
                return resultForCompletedOutcome(outcome, outcome.toWorkData())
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

        if ((isAuto || isUrgent) && !((manual || isAuto) && eligibleReserve) && !NetworkStatus.shouldAttemptNetworkWork(applicationContext)) {
            Log.w(TAG, "Skipped: no usable network")
            // A cache miss (including an expired or duplicate slot) still needs a durable
            // CONNECTED refill after the finite periodic apply retries have already expired.
            BackgroundPrefetchScheduler.refillEmpty(applicationContext)
            if (isAuto) {
                if (periodicApply) {
                    if (!periodicRequestIsCurrent()) return Result.success()
                    val outcome = WallpaperJobOutcome.networkUnavailable()
                    if (requestFingerprint != null && shouldRetryPeriodicTransfer(outcome, runAttemptCount)) return Result.retry()
                    AutoUpdateNotifier.showJobResult(applicationContext, outcome)
                    return Result.failure(outcome.toWorkData())
                }
                AutoUpdateNotifier.showJobResult(applicationContext, WallpaperJobOutcome.networkUnavailable())
                if (isDailyChainAutoRun() || isPeriodicAutoRun()) {
                    return completeScheduledTickWithoutApply(
                        WallpaperJobOutcome.networkUnavailable().toWorkData(),
                    )
                }
                return Result.retry()
            }
            return Result.failure(WallpaperJobOutcome.networkUnavailable().toWorkData())
        }

        var thumb: String? = null
        val progressLock = Mutex()
        suspend fun publish(phase: String, nextThumb: String? = null) {
            progressLock.withLock {
                if (nextThumb != null) thumb = nextThumb
                val preview = thumb
                setProgress(if (!manual || preview == null) workDataOf(PROGRESS_PHASE to phase) else workDataOf(
                    PROGRESS_PHASE to phase, PROGRESS_PREVIEW_URL to preview,
                    PROGRESS_PREVIEW_GENERATION to manualGenerationAtStart, PROGRESS_PREVIEW_FINGERPRINT to snapshotFingerprint,
                ))
            }
        }
        return try {
            publish(PHASE_SEARCHING)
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
                downloadBitmap = { url ->
                    if (!manual) publish(PHASE_DOWNLOADING)
                    downloadBitmap(imageLoader(applicationContext), url, verifiedSources) { upgrades[url] = it }
                },
                upgradeFor = upgrades::get,
                fetchOriginal = { SameArtworkUpgrade.fetch(applicationContext, it) },
                interactive = verifiedSources,
                canReselect = { NetworkStatus.shouldAttemptNetworkWork(applicationContext) },
                onCandidate = { url ->
                    if (manual) {
                        val small = if (url.isEmpty()) "" else WallpaperRenditions.thumbnail(url).orEmpty()
                        trace(if (url.isEmpty()) "reselect" else "candidate host=${AppHttpClient.requestHost(url)} preview=${small.isNotEmpty()}")
                        publish(if (url.isEmpty()) PHASE_SEARCHING else PHASE_DOWNLOADING, small.takeIf { it.length <= 2_048 }.orEmpty())
                    }
                },
                canPersist = {
                    if (isUrgent) {
                        periodicRequestIsCurrent() && shouldPersistUrgentSnapshot(
                            expectedFingerprint = snapshotFingerprint,
                            currentFingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
                            manualGenerationAtStart = manualGenerationAtStart,
                            currentManualGeneration = WallpaperPrefs.readManualRefreshGeneration(prefs),
                        )
                    } else {
                        !isStopped && snapshotFingerprint == WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
                    }
                },
                onPhase = { phase -> publish(phase) },
            )
            val output = outcome.toWorkData()
            trace("finished ok=${outcome.ok} accepted=${outcome.hasAcceptedTarget} reason=${outcome.failureKind}")
            if (isPrefetch && (outcome.superseded || shouldRetryPeriodicTransfer(outcome, runAttemptCount))) {
                return Result.retry()
            }
            if (periodicApply && !outcome.ok) {
                if (!periodicRequestIsCurrent()) return Result.success(WallpaperJobOutcome.superseded(outcome.applyResult).toWorkData())
                if (requestFingerprint != null && shouldRetryPeriodicTransfer(outcome, runAttemptCount)) return Result.retry()
            }
            if (!manual && !periodicApply && outcome.retryRecommended && runAttemptCount < MAX_PERIODIC_TRANSFER_RETRIES) {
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
            if (isUrgent) {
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

    private fun resolveParams(prefs: android.content.SharedPreferences): JobParams {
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

    private suspend fun downloadBitmap(loader: ImageLoader, url: String, manual: Boolean = false,
        onMedium: (WallpaperRenditions.Upgrade) -> Unit = {}): Bitmap? {
        var finished = false
        val totalMs = if (manual) 22_000L else DOWNLOAD_TOTAL_TIMEOUT_MS
        val result = withTimeoutOrNull(totalMs) {
            downloadBitmapWithinBudget(loader, url, manual, totalMs, onMedium).also { finished = true }
        }
        if (!finished) Log.w(TAG, "Image transfer timeout host=${AppHttpClient.requestHost(url)} budgetMs=$totalMs")
        return result
    }

    private suspend fun downloadBitmapWithinBudget(loader: ImageLoader, url: String, manual: Boolean, totalMs: Long,
        onMedium: (WallpaperRenditions.Upgrade) -> Unit): Bitmap? {
        // Coil's data mapper resolves this exact official artwork to assets. Keep the normal
        // decode ceiling but don't claim a success for the public CDN, which was never contacted.
        if (BundledArtwork.assetPath(applicationContext, url) != null) {
            val bitmap = downloadViaCoil(loader, url, ImageProcessor.maxDownloadDimension(applicationContext)).bitmap
            if (bitmap != null) Log.d(TAG, "download ok via packaged asset pixels=${bitmap.width}x${bitmap.height}")
            return bitmap
        }
        val route = NetworkEnvironment.classify(applicationContext)
        val candidates =
            if (manual) WallpaperRenditions.manualCandidates(url, NetworkEnvironment.preferPixivMirrorFirst(route), MAX_DOWNLOAD_CANDIDATES)
            else ImageUrlFallback.candidates(
                url,
                preferPixivProxyFirst = NetworkEnvironment.preferPixivMirrorFirst(route),
                maxCandidates = MAX_DOWNLOAD_CANDIDATES,
            )
        if (candidates.isEmpty()) {
            Log.e(TAG, "download blocked: no allowed candidates")
            return null
        }
        val maxDim = ImageProcessor.maxDownloadDimension(applicationContext)
        val statuses = mutableListOf<Int?>()
        for ((index, candidate) in candidates.withIndex()) {
            val host = AppHttpClient.requestHost(candidate)
            val startedAt = System.nanoTime()
            var finished = false
            // The outer timeout applies to the whole transfer. On the final (or only)
            // host there is no next route to reserve time for.
            val attemptBudget = when {
                index == candidates.lastIndex -> totalMs
                // A qualified Booru sample can be the only practical rendition on a slow
                // route. Independent providers are already racing it; don't force the full
                // multi-megabyte original simply because the sample needed >5s to finish.
                manual && candidates.all { AppHttpClient.requestHost(it) == host } -> 16_000L
                manual -> 6_000L
                else -> DOWNLOAD_CANDIDATE_TIMEOUT_MS
            }
            val response = withTimeoutOrNull(attemptBudget) {
                downloadViaCoil(loader, candidate, maxDim).also { finished = true }
            }
            val bitmap = response?.bitmap?.takeIf {
                WallpaperRenditions.isWallpaperSize(it.width, it.height).also { valid -> if (!valid) it.recycle() }
            }
            statuses.add(response?.status)
            val elapsedMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
            // A reachable CDN returning 404 for one work is not an unhealthy host.
            if (!MissingArtworkWindow.isMissingStatus(response?.status)) EndpointHealthTracker.record(
                candidate,
                success = bitmap != null,
                elapsedMs = elapsedMs,
            )
            bitmap?.let {
                WallpaperRenditions.upgradeAfter(url, candidate, it.width, it.height)?.let(onMedium)
                Log.d(TAG, "download ok via coil host=$host")
                return it
            }
            Log.w(TAG, "download candidate failed host=$host elapsedMs=$elapsedMs timeout=${!finished}")
        }
        MissingArtworkWindow.session.record(url, statuses)
        Log.e(TAG, "download gave up after ${candidates.size} candidate(s)")
        return null
    }

    private data class AssetResponse(val bitmap: Bitmap? = null, val status: Int? = null)

    private suspend fun downloadViaCoil(loader: ImageLoader, url: String, maxDim: Int): AssetResponse {
        return try {
            val request = wallpaperDecodeRequest(applicationContext, url, maxDim)
            when (val outcome = loader.execute(request)) {
                is SuccessResult -> {
                    AssetResponse((outcome.drawable as? BitmapDrawable)?.bitmap)
                }
                is coil.request.ErrorResult -> {
                    val error = outcome.throwable
                    val status = (error as? coil.network.HttpException)?.response?.code
                    Log.w(TAG, "image load host=${AppHttpClient.requestHost(url)} error=${error.javaClass.simpleName} http=${status ?: "-"}")
                    AssetResponse(status = status)
                }
                else -> AssetResponse()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                TAG,
                "coil download failed host=${AppHttpClient.requestHost(url)} " +
                    "type=${e.javaClass.simpleName}",
            )
            AssetResponse()
        }
    }

}

internal fun wallpaperDecodeRequest(context: Context, source: Any, maxDim: Int): ImageRequest =
    ImageRequest.Builder(context)
        .data(if (source is String) com.kuroshimira.nyanpasu.network.BundledArtwork.source(context, source) else source)
        // This square is a ceiling. Exact scaling here enlarges even a native-size
        // image before the worker crops it, blurring detail and consuming extra memory.
        .size(maxDim)
        .scale(coil.size.Scale.FIT)
        .precision(coil.size.Precision.INEXACT)
        .allowHardware(false)
        // The worker owns and recycles this bitmap after processing.
        .memoryCachePolicy(CachePolicy.DISABLED)
        .build()
