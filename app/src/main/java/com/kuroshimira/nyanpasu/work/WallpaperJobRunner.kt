package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.work.Data
import com.kuroshimira.nyanpasu.network.MissingArtworkWindow
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.search.SetuSearchEngine
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplier
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal typealias WallpaperSearch = suspend (Context, SetuSearchEngine.Context, Int) -> SetuSearchEngine.SearchResult

internal object WallpaperJobRunner {

    private const val TAG = "WallpaperJobRunner"
    private const val SEARCH_TIMEOUT_HOME_MS = 30_000L
    private const val SEARCH_TIMEOUT_LOCK_MS = 30_000L
    private const val FOREGROUND_OPERATION_MS = 52_000L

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
        search: WallpaperSearch = SetuSearchEngine::searchDetailed,
        apply: suspend (Context, Bitmap, Int, Int, Bitmap?) -> WallpaperApplyResult = WallpaperApplier::applyForStates,
        onPhase: suspend (String) -> Unit = {},
        missing: MissingArtworkWindow = MissingArtworkWindow.session,
        interactive: Boolean = false,
        canReselect: () -> Boolean = { true },
        onCandidate: suspend (String) -> Unit = {},
        upgradeFor: (String) -> WallpaperRenditions.Upgrade? = { null },
        fetchOriginal: (suspend (String) -> Bitmap?)? = null,
    ): WallpaperJobOutcome {
        val excluded = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val transfer = if (interactive)
            InteractiveWallpaperTransfer(search, downloadBitmap, missing, canPersist, canReselect) else null
        suspend fun attempt(): WallpaperJobOutcome {
            val omit = excluded + missing.keys()
            val plainSearch: WallpaperSearch = { ctx, criteria, mode ->
                val result = search(ctx, criteria, mode)
                if (WallpaperImageIdentity.dedupeKey(result.url) in omit) result.copy(url = "") else result
            }
            return runCandidate(context, styleValue, strictTags, softTags, homeState, lockState, r18Mode,
                isUrgent, bufferSlot, recentUrls + omit, downloadBitmap = { url ->
                    if (transfer != null) transfer.take(url) else downloadBitmap(url).also { bitmap ->
                        val key = WallpaperImageIdentity.dedupeKey(url)
                        if (bitmap == null && key in missing.keys()) excluded.add(key)
                    }
                }, canPersist = canPersist,
                search = if (transfer == null) plainSearch else { ctx, criteria, mode ->
                    transfer.select(ctx, criteria, mode, onCandidate)
                }, searchLock = if (transfer == null) plainSearch else { ctx, criteria, mode ->
                    transfer.select(ctx, criteria, mode)
                }, interactiveSearch = interactive, apply = apply, onPhase = onPhase, onCandidate = if (interactive) ({}) else onCandidate,
                rejectCollision = { excluded.add(WallpaperImageIdentity.dedupeKey(it)) },
                upgradeFor = upgradeFor, fetchOriginal = fetchOriginal)
        }
        try {
            val first = attempt()
            if (first.ok || first.hasAcceptedTarget || excluded.isEmpty() || !canPersist()) return first
            if (interactive && !canReselect()) return first
            if (interactive) onCandidate("")
            // Pixel collisions (or missing assets during prefetch) require a new artwork.
            // Transfer retries themselves are per target; a failed lock never discards a ready home for a retry.
            val second = attempt()
            return if (second.failureKind == WallpaperFailureKind.NO_MATCH && !second.retryRecommended) first else second
        } finally {
            transfer?.close()
        }
    }

    private suspend fun runCandidate(
        context: Context, styleValue: Int, strictTags: Array<String>, softTags: Array<String>,
        homeState: Int, lockState: Int, r18Mode: Int, isUrgent: Boolean, bufferSlot: String,
        recentUrls: Set<String>, downloadBitmap: suspend (String) -> Bitmap?, canPersist: () -> Boolean,
        search: WallpaperSearch, searchLock: WallpaperSearch, interactiveSearch: Boolean, apply: suspend (Context, Bitmap, Int, Int, Bitmap?) -> WallpaperApplyResult,
        onPhase: suspend (String) -> Unit, onCandidate: suspend (String) -> Unit, rejectCollision: (String) -> Unit,
        upgradeFor: (String) -> WallpaperRenditions.Upgrade?, fetchOriginal: (suspend (String) -> Bitmap?)?,
    ): WallpaperJobOutcome = withContext(Dispatchers.IO) {
        val targetFilename = when {
            isUrgent -> WallpaperFiles.HOME
            bufferSlot == "b" -> WallpaperFiles.BUFFER_B
            else -> WallpaperFiles.BUFFER_A
        }
        val dual = WallpaperTargetMode.isDualMode(homeState, lockState)
        val prefs = WallpaperPrefs.prefs(context)
        val homeRequired = WallpaperTargetMode.homeRequired(homeState)

        val searchCtx = SetuSearchEngine.Context(
            styleValue = styleValue,
            strictTags = strictTags,
            softTags = softTags,
            recentUrls = recentUrls,
            interactive = interactiveSearch,
        )

        if (!homeRequired && lockState <= 0) return@withContext WallpaperJobOutcome(ok = true)
        val searchResult = withTimeoutOrNull(if (interactiveSearch) FOREGROUND_OPERATION_MS else SEARCH_TIMEOUT_HOME_MS) {
            search(context, searchCtx, r18Mode)
        }
        coroutineContext.ensureActive()
        if (!canPersist()) return@withContext WallpaperJobOutcome.superseded()
        if (searchResult?.downloadFailed == true) return@withContext WallpaperJobOutcome.downloadFailed()
        if (searchResult == null || searchResult.timedOut) {
            Log.w(TAG, "Wallpaper search timed out")
            return@withContext WallpaperJobOutcome.searchTimedOut()
        }
        val homeUrl = searchResult.url
        if (homeUrl.isEmpty()) {
            Log.w(TAG, "Wallpaper search returned no URL")
            return@withContext WallpaperJobOutcome.searchFailed()
        }

        val needsDualSearch = WallpaperPipeline.needsDualSearch(isUrgent, homeState, lockState)
        if (!canPersist()) return@withContext WallpaperJobOutcome.superseded()
        onCandidate(homeUrl)
        var lockFetch = LockFetch()
        suspend fun fetchLock(): LockFetch {
            val (url, failed, timedOut, failedTransfer) =
                resolveIndependentLockUrl(context, searchCtx, r18Mode, homeUrl, searchLock)
            if (failed || url.isEmpty()) return LockFetch(url = url, searchFailed = !failedTransfer,
                searchTimedOut = timedOut, downloadFailed = failedTransfer)
            val bitmap = downloadBitmap(url)
            return LockFetch(url = url, bitmap = bitmap, downloadFailed = bitmap == null)
        }
        val homeBitmap = if (needsDualSearch && !interactiveSearch) {
            coroutineScope {
                val home = async { downloadBitmap(homeUrl) }
                val lock = async { fetchLock() }
                home.await().also { lockFetch = lock.await() }
            }
        } else {
            // Interactive search already decoded the home. Keep it owned by the session while
            // the independent lock is being selected, including if that coroutine is cancelled.
            if (needsDualSearch) lockFetch = fetchLock()
            downloadBitmap(homeUrl)
        }
        if (homeBitmap == null) {
            lockFetch.bitmap?.takeIf { !it.isRecycled }?.recycle()
            return@withContext WallpaperJobOutcome.downloadFailed()
        }
        val lockUrl = lockFetch.url
        val lockSearchFailed = lockFetch.searchFailed

        onPhase(WallpaperWorker.PHASE_PROCESSING)
        var processedHome = ImageProcessor.centerCrop(context, homeBitmap, recycleSource = true)
        var lockBitmapForApply = lockFetch.bitmap?.let { ImageProcessor.centerCrop(context, it, recycleSource = true) }
        val lockDownloadFailed = lockFetch.downloadFailed
        var homeImageFingerprint = WallpaperImageFingerprint.fromBitmap(processedHome)
        var lockImageFingerprint = lockBitmapForApply?.let(WallpaperImageFingerprint::fromBitmap)
        val homeSampleHash = homeImageFingerprint
        val lockSampleHash = lockImageFingerprint
        val primaryTarget = if (homeState > 0) "home" else "lock"
        val originalHome = upgradeFor(homeUrl)
        val upgradedUrls = mutableSetOf<String>()
        val requests = buildList {
            if (originalHome != null) add(SameArtworkUpgrade.Request(homeUrl, originalHome, primaryTarget))
            upgradeFor(lockUrl)?.let { add(SameArtworkUpgrade.Request(lockUrl, it, "lock")) }
        }
        if (isUrgent && canPersist() && (!dual || lockBitmapForApply != null) && fetchOriginal != null && requests.isNotEmpty()) {
            try {
                val hd = SameArtworkUpgrade.collect(context, requests, "network", fetchOriginal)
                for (request in requests) {
                    val bitmap = hd[request.artwork]
                    val isHome = request.artwork == homeUrl
                    val hash = if (isHome) homeImageFingerprint else lockImageFingerprint
                    val useHd = hash != null && SameArtworkUpgrade.verified(bitmap, hash)
                    if (useHd && bitmap != null) {
                        upgradedUrls.add(request.artwork)
                        if (isHome) {
                            processedHome.recycle(); processedHome = bitmap
                            homeImageFingerprint = WallpaperImageFingerprint.fromBitmap(bitmap)
                        } else {
                            lockBitmapForApply?.recycle(); lockBitmapForApply = bitmap
                            lockImageFingerprint = WallpaperImageFingerprint.fromBitmap(bitmap)
                        }
                    } else bitmap?.recycle()
                    SameArtworkUpgrade.trace(request.target, "network", if (useHd) "hd" else "medium",
                        if (useHd) "verified" else "kept-sample")
                }
            } catch (e: Throwable) {
                processedHome.recycle(); lockBitmapForApply?.recycle(); throw e
            }
        }

        var lockCollision = false
        suspend fun persistAndApply(lockUrl: String, lockBitmapForApply: Bitmap?, lockImageFingerprint: WallpaperImageFingerprint?,
            selectedLockSample: WallpaperImageFingerprint? = lockSampleHash): WallpaperJobOutcome {
            onPhase(if (isUrgent) WallpaperWorker.PHASE_APPLYING else WallpaperWorker.PHASE_SAVING)
            if (!canPersist()) {
                Log.d(TAG, "Job superseded by newer settings or a manual refresh")
                return WallpaperJobOutcome.superseded()
            }
            // An enqueue can race a previous fill finishing. The reservation belongs to the
            // next consumer; a second producer must not replace it even with a distinct image.
            if (!isUrgent && BackgroundPrefetchScheduler.isSlotReady(
                    context, prefs, bufferSlot, WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
                )
            ) return WallpaperJobOutcome(ok = true)
            // Recheck after taking the write lock: another worker may have reserved or displayed
            // the same pixels while this worker was downloading. Rejection never consumes a slot.
            val recent = recentImageFingerprints(context, prefs)
            val usedUrls = WallpaperPrefs.recentAppliedUrlsForDedup(prefs)
            if (!WallpaperImageIdentity.differsFromAny(homeUrl, usedUrls) ||
                WallpaperPrefs.isRecentImageFingerprint(homeImageFingerprint, recent) ||
                (homeSampleHash != homeImageFingerprint && WallpaperPrefs.isRecentImageFingerprint(homeSampleHash, recent))) {
                rejectCollision(homeUrl)
                return WallpaperJobOutcome.retryableNoMatch()
            }
            val lockHashes = listOfNotNull(lockImageFingerprint, selectedLockSample).distinct()
            if (lockImageFingerprint != null && (!WallpaperImageIdentity.differsFromAny(lockUrl, WallpaperPrefs.recentUrlsForDedup(prefs)) ||
                lockHashes.any { candidate ->
                    candidate.isNear(homeImageFingerprint) || candidate.isNear(homeSampleHash) ||
                        WallpaperPrefs.isRecentImageFingerprint(candidate, recent)
                })) {
                lockCollision = true
                return WallpaperJobOutcome.retryableNoMatch()
            }

            if (!isUrgent) {
                val otherSlot = if (bufferSlot == "b") "a" else "b"
                val otherUrl = WallpaperPrefs.readBufferSourceUrl(prefs, otherSlot)
                if (otherUrl != null && WallpaperImageIdentity.isSameImage(homeUrl, otherUrl)) {
                    rejectCollision(homeUrl)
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
                WallpaperPrefs.saveBufferSourceUrl(
                    prefs,
                    bufferSlot,
                    homeUrl,
                    fingerprint,
                    homeImageFingerprint,
                    originalHome,
                )
                if (!canPersist()) {
                    WallpaperFiles.bufferFile(context, bufferSlot).delete()
                    WallpaperPrefs.clearBufferSourceUrl(prefs, bufferSlot)
                    return WallpaperJobOutcome.superseded()
                }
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
                    failureKind = when {
                        lockDownloadFailed -> WallpaperFailureKind.DOWNLOAD
                        lockFetch.searchTimedOut -> WallpaperFailureKind.TIMEOUT
                        else -> WallpaperFailureKind.NO_MATCH
                    },
                )
            }

            WallpaperHistory.backup(context)
            if (!canPersist()) return WallpaperJobOutcome.superseded()
            fun logDelivery(target: String, url: String) {
                val packaged = com.kuroshimira.nyanpasu.network.BundledArtwork.assetPath(context, url) != null
                val tier = when {
                    url in upgradedUrls -> "hd"
                    upgradeFor(url) != null -> "medium"
                    else -> "source"
                }
                SameArtworkUpgrade.trace(target, if (packaged) "packaged" else "network", tier, "apply")
            }
            logDelivery(primaryTarget, homeUrl)
            if (lockBitmapForApply != null) logDelivery("lock", lockUrl)
            val applyResult = apply(context, processedHome, homeState, lockState, lockBitmapForApply)
            val accepted = applyResult.acceptedTargets(homeState, lockState)
            // The OS has already displayed these pixels, even if settings or local storage change.
            if (accepted.homeOk || (accepted.lockOk && lockBitmapForApply == null)) {
                recordDisplayedArtwork(prefs, homeUrl, homeImageFingerprint, homeSampleHash)
            }
            if (accepted.lockOk && lockImageFingerprint != null) {
                recordDisplayedArtwork(prefs, lockUrl, lockImageFingerprint, selectedLockSample)
            }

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
                return WallpaperJobOutcome.superseded(accepted)
            }

            try {
                if (accepted.homeOk) {
                    if (!saveAcceptedPreview(context, processedHome, WallpaperFiles.HOME, canPersist) || !canPersist()) {
                        return WallpaperJobOutcome.superseded(accepted)
                    }
                    WallpaperPrefs.saveHomeSourceUrl(prefs, homeUrl)
                }
                if (accepted.lockOk) {
                    if (!saveAcceptedPreview(context, lockBitmapForApply ?: processedHome, WallpaperFiles.LOCK, canPersist)) {
                        return WallpaperJobOutcome.superseded(accepted)
                    }
                } else if (canPersist() && WallpaperPipeline.shouldInvalidateStoredLock(homeState, lockState, applyResult)) {
                    WallpaperFiles.lockFile(context).delete()
                }
            } catch (e: Exception) {
                return acceptedPreviewFailure(context, homeState, lockState, accepted, canPersist, e)
            }
            if (!canPersist()) return WallpaperJobOutcome.superseded(accepted)
            WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, applyResult)
            if (ok) WallpaperPrefs.clearDualComplementCooldown(prefs)

            return WallpaperJobOutcome(
                ok = ok,
                applyResult = accepted,
                lockSearchFailed = lockSearchFailed,
                lockDownloadFailed = lockDownloadFailed,
            )
        }

        try {
            val first = WallpaperWriteGuard.withWriteLock { persistAndApply(lockUrl, lockBitmapForApply, lockImageFingerprint) }
            if (!lockCollision || !canPersist()) return@withContext first
            // Only the lock picture was a duplicate. Keep the downloaded home and try one new lock,
            // outside the write mutex; all checks run again before applying either picture.
            lockBitmapForApply?.recycle()
            val next = resolveIndependentLockUrl(context, searchCtx.copy(recentUrls = recentUrls + lockUrl), r18Mode, homeUrl, searchLock)
            if (next.failed) return@withContext when {
                next.downloadFailed -> WallpaperJobOutcome.downloadFailed()
                next.timedOut -> WallpaperJobOutcome.searchTimedOut()
                else -> first
            }
            if (WallpaperImageIdentity.isSameImage(next.url, lockUrl)) return@withContext first
            val replacement = downloadBitmap(next.url) ?: return@withContext WallpaperJobOutcome.downloadFailed()
            val cropped = ImageProcessor.centerCrop(context, replacement, recycleSource = true)
            var hd: Bitmap? = null
            try {
                val sampleHash = WallpaperImageFingerprint.fromBitmap(cropped)
                if (canPersist()) hd = SameArtworkUpgrade.verifiedLock(context, next.url, sampleHash, upgradeFor(next.url), fetchOriginal)
                val final = hd ?: cropped
                if (hd != null) upgradedUrls.add(next.url)
                val fingerprint = if (hd == null) sampleHash else WallpaperImageFingerprint.fromBitmap(final)
                return@withContext WallpaperWriteGuard.withWriteLock { persistAndApply(next.url, final, fingerprint, sampleHash) }
            } finally {
                hd?.takeUnless { it.isRecycled }?.recycle()
                if (!cropped.isRecycled) cropped.recycle()
            }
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
        val searchTimedOut: Boolean = false,
        val bitmap: Bitmap? = null,
        val downloadFailed: Boolean = false,
    )

    private fun recentImageFingerprints(
        context: Context,
        prefs: android.content.SharedPreferences,
    ): Set<WallpaperImageFingerprint> {
        val result = WallpaperPrefs.readRecentImageFingerprints(prefs).toMutableSet()
        val (homeState, lockState) = WallpaperPrefs.readHomeLockState(prefs)
        if (homeState > 0) {
            WallpaperImageFingerprint.fromFile(WallpaperFiles.homeFile(context))?.let { fingerprint ->
                result.add(fingerprint)
                WallpaperPrefs.appendRecentImageFingerprint(prefs, fingerprint)
            }
        }
        if (lockState > 0) {
            WallpaperImageFingerprint.fromFile(WallpaperFiles.lockFile(context))?.let { fingerprint ->
                result.add(fingerprint)
                WallpaperPrefs.appendRecentImageFingerprint(prefs, fingerprint)
            }
        }
        val expected = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        for (slot in listOf("a", "b")) {
            val file = WallpaperFiles.bufferFile(context, slot)
            if (!WallpaperFiles.isPrefetchFresh(file) ||
                WallpaperPrefs.readBufferFingerprint(prefs, slot) != expected
            ) continue
            (WallpaperPrefs.readBufferImageFingerprint(prefs, slot)
                ?: WallpaperImageFingerprint.fromFile(file))?.let(result::add)
        }
        return result
    }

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
        search: WallpaperSearch = SetuSearchEngine::searchDetailed,
        apply: suspend (Context, Bitmap, Int, Int, Bitmap?) -> WallpaperApplyResult = WallpaperApplier::applyForStates,
        canPersist: () -> Boolean = { true },
        interactive: Boolean = false,
        canReselect: () -> Boolean = { true },
        upgradeFor: (String) -> WallpaperRenditions.Upgrade? = { null },
        fetchOriginal: (suspend (String) -> Bitmap?)? = null,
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
        val homeUrl = WallpaperPrefs.readHomeSourceUrl(prefs)
        if (homeUrl.isBlank()) {
            Log.w(TAG, "Complement: missing HOME_SOURCE_URL, lock dedupe may be weaker")
        }
        val searchCtx =
            SetuSearchEngine.Context(
                styleValue = styleValue,
                strictTags = strictTags,
                softTags = softTags,
                recentUrls = WallpaperPrefs.recentUrlsForDedup(prefs) + MissingArtworkWindow.session.keys(),
                interactive = interactive,
            )
        val transfer = if (interactive)
            InteractiveWallpaperTransfer(search, downloadBitmap, MissingArtworkWindow.session, canPersist, canReselect) else null
        val lockUrl: String
        val lockRaw: Bitmap
        try {
            val resolve: WallpaperSearch = if (transfer == null) search else { ctx, criteria, mode ->
                transfer.select(ctx, criteria, mode)
            }
            val lockResult = resolveIndependentLockUrl(context, searchCtx, r18Mode, homeUrl, resolve)
            if (!canPersist()) return@withContext WallpaperJobOutcome.superseded()
            lockUrl = lockResult.url
            if (lockResult.failed || lockUrl.isEmpty()) {
                return@withContext WallpaperJobOutcome(ok = false, applyResult = WallpaperApplyResult(false, false),
                    lockSearchFailed = !lockResult.downloadFailed, lockDownloadFailed = lockResult.downloadFailed,
                    failureKind = when {
                        lockResult.downloadFailed -> WallpaperFailureKind.DOWNLOAD
                        lockResult.timedOut -> WallpaperFailureKind.TIMEOUT
                        else -> WallpaperFailureKind.NO_MATCH
                    })
            }
            lockRaw = (if (transfer != null) transfer.take(lockUrl) else downloadBitmap(lockUrl))
                ?: return@withContext WallpaperJobOutcome.downloadFailed().copy(lockDownloadFailed = true)
        } finally {
            transfer?.close()
        }
        // Hold the existing home in memory only once we have a distinct lock to compare and apply.
        val homeBitmap = BitmapFactory.decodeFile(homeFile.absolutePath)?.let {
            ImageProcessor.downscaleIfNeeded(it, ImageProcessor.maxDownloadDimension(context))
        } ?: run {
            lockRaw.recycle()
            return@withContext WallpaperJobOutcome.downloadFailed()
        }
        val lockSample = ImageProcessor.centerCrop(context, lockRaw, recycleSource = true)
        var lockHd: Bitmap? = null
        try {
            val currentHomeFingerprint = WallpaperImageFingerprint.fromBitmap(homeBitmap)
            val sampleFingerprint = WallpaperImageFingerprint.fromBitmap(lockSample)
            val spec = upgradeFor(lockUrl)
            if (canPersist()) lockHd = SameArtworkUpgrade.verifiedLock(context, lockUrl, sampleFingerprint, spec, fetchOriginal)
            val lockBitmap = lockHd ?: lockSample
            val lockFingerprint = if (lockHd == null) sampleFingerprint else WallpaperImageFingerprint.fromBitmap(lockBitmap)
            return@withContext WallpaperWriteGuard.withWriteLock {
                if (!canPersist()) return@withWriteLock WallpaperJobOutcome.superseded()
                val recent = recentImageFingerprints(context, prefs)
                if (!WallpaperImageIdentity.differsFromAny(lockUrl, WallpaperPrefs.recentUrlsForDedup(prefs)) ||
                    listOf(sampleFingerprint, lockFingerprint).any { it.isNear(currentHomeFingerprint) ||
                        WallpaperPrefs.isRecentImageFingerprint(it, recent) }
                ) return@withWriteLock WallpaperJobOutcome.retryableNoMatch()
                WallpaperHistory.backup(context)

                if (!canPersist()) {
                    return@withWriteLock WallpaperJobOutcome.superseded()
                }
                SameArtworkUpgrade.trace("lock", "complement", if (lockHd != null) "hd" else if (spec != null) "medium" else "source", "apply")
                val applyResult = apply(context, homeBitmap, homeState, lockState, lockBitmap)
                if (applyResult.homeOk) recordDisplayedArtwork(prefs, homeUrl, currentHomeFingerprint)
                if (applyResult.lockOk) recordDisplayedArtwork(prefs, lockUrl, lockFingerprint, sampleFingerprint)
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
                    return@withWriteLock WallpaperJobOutcome.superseded(applyResult)
                }
                if (applyResult.lockOk) {
                    try {
                        if (!saveAcceptedPreview(context, lockBitmap, WallpaperFiles.LOCK, canPersist) || !canPersist()) {
                            return@withWriteLock WallpaperJobOutcome.superseded(applyResult)
                        }
                    } catch (e: Exception) {
                        return@withWriteLock acceptedPreviewFailure(context, homeState, lockState, applyResult, canPersist, e)
                    }
                }
                if (!ok) return@withWriteLock WallpaperJobOutcome(ok = false, applyResult = applyResult)
                WallpaperPrefs.markSystemSyncedIfComplete(context, homeState, lockState, applyResult)
                WallpaperPrefs.clearDualComplementCooldown(prefs)
                WallpaperJobOutcome(ok = true, applyResult = applyResult)
            }
        } finally {
            homeBitmap.takeIf { !it.isRecycled }?.recycle()
            lockHd?.takeUnless { it.isRecycled }?.recycle()
            lockSample.takeUnless { it.isRecycled }?.recycle()
        }
    }

    private data class LockUrl(val url: String, val failed: Boolean, val timedOut: Boolean = false, val downloadFailed: Boolean = false)

    private suspend fun resolveIndependentLockUrl(
        context: Context,
        searchCtx: SetuSearchEngine.Context,
        r18Mode: Int,
        homeUrl: String,
        search: WallpaperSearch,
    ): LockUrl {
        val searchResult = withTimeoutOrNull(if (searchCtx.interactive) FOREGROUND_OPERATION_MS else SEARCH_TIMEOUT_LOCK_MS) {
            search(context, searchCtx.copy(recentUrls = searchCtx.recentUrls + homeUrl), r18Mode)
        }
        return if (searchResult?.downloadFailed == true) {
            LockUrl("", failed = true, downloadFailed = true)
        } else if (searchResult == null || searchResult.timedOut) {
            Log.e(TAG, "Independent lock search timed out")
            LockUrl("", failed = true, timedOut = true)
        } else if (searchResult.url.isEmpty() || WallpaperImageIdentity.isSameImage(searchResult.url, homeUrl)) {
            Log.w(TAG, "Independent lock: no distinct URL")
            LockUrl("", failed = true)
        } else {
            LockUrl(searchResult.url, failed = false)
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
    val hasAcceptedTarget: Boolean get() = applyResult.homeOk || applyResult.lockOk
    fun isPreApplyFailure(): Boolean = !ok && !hasAcceptedTarget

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

        fun searchTimedOut(): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = false,
                applyResult = WallpaperApplyResult(homeOk = false, lockOk = false),
                failureKind = WallpaperFailureKind.TIMEOUT,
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

        fun previewFailed(accepted: WallpaperApplyResult): WallpaperJobOutcome =
            WallpaperJobOutcome(ok = false, applyResult = accepted, failureKind = WallpaperFailureKind.PREVIEW)

        fun superseded(accepted: WallpaperApplyResult = WallpaperApplyResult(false, false)): WallpaperJobOutcome =
            WallpaperJobOutcome(
                ok = true,
                applyResult = accepted,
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
    TIMEOUT,
    PREVIEW,
}
