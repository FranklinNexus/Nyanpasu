package com.kuroshimira.nyanpasu.ui

import android.view.View
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.NetworkType
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import com.kuroshimira.nyanpasu.work.WallpaperWorkObserver
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import java.util.UUID
import java.util.concurrent.TimeUnit
import com.google.common.util.concurrent.ListenableFuture

/** 手动 Refresh / urgent 队列的按钮状态与 WorkManager 入队。 */
class RefreshWorkController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val workObserver: () -> WallpaperWorkObserver,
    private val callbacks: Callbacks,
    private val readWork: (UUID) -> ListenableFuture<WorkInfo?> = { WorkManager.getInstance(activity).getWorkInfoById(it) },
) {

    interface Callbacks {
        fun isFinishing(): Boolean
        fun buildWorkInput(isUrgent: Boolean, prefetchSlot: String, complementLockOnly: Boolean): Data
        fun onManualRefreshInterrupted()
        fun onManualStatusUnavailable()
        fun onManualRefreshStarted(id: UUID, generation: Long)
        fun onManualRefreshEnded(id: UUID, applied: WallpaperApplyResult?)
        fun onManualUrgentSuccess(outcome: WallpaperJobOutcome)
        fun onManualUrgentFailure(outcome: WallpaperJobOutcome)
        fun onBackgroundUrgentFinished(outcome: WallpaperJobOutcome)
        fun onLockComplementFinished(succeeded: Boolean)
        fun onAutoApplyFinished(outcome: WallpaperJobOutcome)
        fun refillPrefetchSlots()
    }

    var manualRefreshInProgress = false
        private set

    private var lastHandledUrgentWorkId: UUID? = null
    private var currentManualWorkId: UUID? = null
    private var unconfirmedId: UUID? = null
    private var submittingId: UUID? = null
    private val handler = Handler(Looper.getMainLooper())
    private var checkingMissingId: UUID? = null
    private var recoveryCallback: Runnable? = null
    private var checkSequence = 0L
    private var manualStatus = R.string.status_summoning
    private var currentComplementWorkId: UUID? = null
    private var lastHandledComplementWorkId: UUID? = null
    private var lastHandledAutoWorkId: UUID? = null
    private var lastComplementEnqueueAtMs = 0L

    fun isApplyWorkBusy(): Boolean = workObserver().isApplyWorkBusyCached()

    fun isComplementWorkBusy(): Boolean = workObserver().isComplementWorkBusyCached()

    fun updateBusyState() {
        if (callbacks.isFinishing()) return
        val applyBusy = isApplyWorkBusy()
        if (manualRefreshInProgress) {
            binding.progressBar.visibility = View.VISIBLE
            binding.btnUpdate.isEnabled = false
            binding.btnUpdate.text = activity.getString(manualStatus)
        } else {
            binding.progressBar.visibility = if (applyBusy) View.VISIBLE else View.GONE
            // Background work is replaceable by a user action; it must not make Refresh inert.
            binding.btnUpdate.isEnabled = true
            binding.btnUpdate.text = activity.getString(R.string.btn_refresh)
        }
    }

    fun reconcileRefreshButton(infos: List<WorkInfo>) {
        val prefs = WallpaperPrefs.prefs(activity)
        val manualInfos = infos.filter { it.tags.contains(WallpaperWorkNames.TAG_MANUAL_REFRESH) }
        val activeId =
            currentManualWorkId
                ?: WallpaperPrefs.readActiveManualWorkId(prefs)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (activeId == null) {
            manualInfos.firstOrNull { it.id == unconfirmedId && it.state.isFinished }?.let {
                if (it.state != WorkInfo.State.CANCELLED) handleApplyUrgentFinished(it.state == WorkInfo.State.SUCCEEDED, it)
                unconfirmedId = null
            }
            if (manualRefreshInProgress) {
                manualRefreshInProgress = false
                resetRefreshButton()
            }
            return
        }
        currentManualWorkId = activeId
        val activeInfos = manualInfos.filter { it.id == activeId }
        val active = activeInfos.firstOrNull { !it.state.isFinished }
        if (active != null) {
            stopStatusRecovery()
            if (!manualRefreshInProgress) {
                manualRefreshInProgress = true
                binding.progressBar.visibility = View.VISIBLE
                binding.btnUpdate.isEnabled = false
            }
            manualStatus = statusFor(active)
            binding.btnUpdate.text = activity.getString(manualStatus)
            // A terminal LiveData emission may be lost across pause/resume; read the same row again.
            deferStatus(8_000L) {
                if (currentManualWorkId == activeId && !callbacks.isFinishing()) confirmMissingManualWork(activeId)
            }
            return
        }
        activeInfos.firstOrNull { it.state.isFinished }?.let { info ->
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> handleApplyUrgentFinished(true, info)
                WorkInfo.State.FAILED -> handleApplyUrgentFinished(false, info)
                WorkInfo.State.CANCELLED -> {
                    lastHandledUrgentWorkId = info.id
                    endManualWork(info.id)
                    callbacks.onManualRefreshInterrupted()
                }
                else -> Unit
            }
            return
        }
        // A replaced/pruned work row may never trigger another emission: confirm a missing ID
        // after enqueue commits, instead of leaving Refresh disabled until a timeout/onResume.
        manualRefreshInProgress = true
        binding.progressBar.visibility = View.VISIBLE
        binding.btnUpdate.isEnabled = false
        binding.btnUpdate.text = activity.getString(manualStatus)
        if (activeInfos.isEmpty()) confirmMissingManualWork(activeId)
    }

    private fun confirmMissingManualWork(id: UUID) {
        if (submittingId == id || checkingMissingId == id) return
        stopStatusRecovery()
        checkingMissingId = id
        readStatus(id, 0)
    }

    // Only read WorkManager here. Retrying a status check must never enqueue a second wallpaper change.
    private fun readStatus(id: UUID, attempt: Int) {
        val ticket = ++checkSequence
        fun current() = ticket == checkSequence && currentManualWorkId == id && !callbacks.isFinishing()
        fun retry() {
            if (!current()) return
            stopStatusRecovery()
            if (attempt == 2) {
                endManualWork(id)
                unconfirmedId = id
                callbacks.onManualStatusUnavailable()
                return
            }
            checkingMissingId = id
            deferStatus(500L shl attempt) { if (checkingMissingId == id && !callbacks.isFinishing()) readStatus(id, attempt + 1) }
        }
        deferStatus(2_000L) { retry() }
        try {
            val query = readWork(id)
            query.addListener({
                if (!current()) return@addListener
                val info = try { query.get() } catch (_: Exception) { retry(); return@addListener }
                stopStatusRecovery()
                if (info == null || WallpaperWorkNames.TAG_MANUAL_REFRESH !in info.tags) {
                    endManualWork(id)
                    callbacks.onManualRefreshInterrupted()
                } else reconcileRefreshButton(listOf(info))
            }, ContextCompat.getMainExecutor(activity))
        } catch (_: Exception) { retry() }
    }

    private fun deferStatus(delay: Long, action: () -> Unit) {
        recoveryCallback?.let(handler::removeCallbacks)
        recoveryCallback = Runnable(action).also { handler.postDelayed(it, delay) }
    }

    fun stopStatusRecovery() {
        checkSequence++
        checkingMissingId = null
        recoveryCallback?.let(handler::removeCallbacks)
        recoveryCallback = null
    }

    private fun endManualWork(id: UUID, applied: WallpaperApplyResult? = null) {
        if (currentManualWorkId != id) return
        stopStatusRecovery()
        callbacks.onManualRefreshEnded(id, applied)
        currentManualWorkId = null
        manualRefreshInProgress = false
        val prefs = WallpaperPrefs.prefs(activity)
        if (WallpaperPrefs.readActiveManualWorkId(prefs) == id.toString()) {
            WallpaperPrefs.clearActiveManualWorkId(prefs)
        }
        manualStatus = R.string.status_summoning
        resetRefreshButton()
    }

    fun handleApplyUrgentFinished(succeeded: Boolean, info: WorkInfo) {
        if (info.id == lastHandledUrgentWorkId) return
        val prefs = WallpaperPrefs.prefs(activity)
        val isManualJob = info.tags.contains(WallpaperWorkNames.TAG_MANUAL_REFRESH)
        if (isManualJob) {
            val activeId =
                currentManualWorkId
                    ?: WallpaperPrefs.readActiveManualWorkId(prefs)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                    ?: unconfirmedId
            if (info.id != activeId) return
            unconfirmedId = null
            currentManualWorkId = activeId
            lastHandledUrgentWorkId = info.id
            WallpaperPrefs.saveLastHandledUrgentWorkId(prefs, info.id)
            val outcome = WallpaperJobOutcome.fromWorkData(info.outputData)
            endManualWork(info.id, outcome.applyResult.takeUnless { outcome.superseded })
            if (outcome.superseded) return
            if (info.outputData == Data.EMPTY) {
                callbacks.onManualRefreshInterrupted()
                return
            }
            if (succeeded && outcome.ok && outcome.hasAcceptedTarget) {
                callbacks.onManualUrgentSuccess(outcome)
                callbacks.refillPrefetchSlots()
            } else {
                callbacks.onManualUrgentFailure(outcome)
                if (outcome.hasAcceptedTarget) callbacks.refillPrefetchSlots()
            }
            return
        }
        lastHandledUrgentWorkId = info.id
        val outcome = WallpaperJobOutcome.fromWorkData(info.outputData)
        if (outcome.superseded || info.outputData == Data.EMPTY) return
        callbacks.onBackgroundUrgentFinished(outcome)
        if (outcome.hasAcceptedTarget) callbacks.refillPrefetchSlots()
    }

    fun handleComplementFinished(succeeded: Boolean, info: WorkInfo) {
        if (info.id == lastHandledComplementWorkId) return
        val prefs = WallpaperPrefs.prefs(activity)
        val activeId =
            currentComplementWorkId
                ?: WallpaperPrefs.readActiveComplementWorkId(prefs)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (activeId != null && info.id != activeId) return
        lastHandledComplementWorkId = info.id
        currentComplementWorkId = null
        WallpaperPrefs.saveLastHandledComplementWorkId(prefs, info.id)
        WallpaperPrefs.clearActiveComplementWorkId(prefs)
        if (WallpaperJobOutcome.fromWorkData(info.outputData).superseded) return
        callbacks.onLockComplementFinished(succeeded)
        if (succeeded) callbacks.refillPrefetchSlots()
    }

    fun handleAutoApplyFinished(info: WorkInfo) {
        if (info.id == lastHandledAutoWorkId) return
        lastHandledAutoWorkId = info.id
        // A daily chain may finish SUCCEEDED without setting anything; a FAILED worker may
        // already have updated one screen. The wallpaper receipt determines the visible result.
        val outcome = WallpaperJobOutcome.fromWorkData(info.outputData)
        if (outcome.superseded || !outcome.hasAcceptedTarget) return
        callbacks.onAutoApplyFinished(outcome)
        callbacks.refillPrefetchSlots()
    }

    fun reconcileComplementWork(infos: List<WorkInfo>) {
        val prefs = WallpaperPrefs.prefs(activity)
        val activeId =
            currentComplementWorkId
                ?: WallpaperPrefs.readActiveComplementWorkId(prefs)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?: return
        currentComplementWorkId = activeId
        infos.firstOrNull { it.id == activeId && it.state.isFinished }?.let { info ->
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> handleComplementFinished(true, info)
                WorkInfo.State.FAILED -> handleComplementFinished(false, info)
                WorkInfo.State.CANCELLED -> {
                    currentComplementWorkId = null
                    WallpaperPrefs.clearActiveComplementWorkId(prefs)
                }
                else -> Unit
            }
            return
        }
        if (infos.none { it.id == activeId } && WallpaperPrefs.isActiveComplementWorkStale(prefs)) {
            currentComplementWorkId = null
            WallpaperPrefs.clearActiveComplementWorkId(prefs)
        }
    }

    /** 用户点 Refresh：取消 complement / 后台 urgent，强制入队手动任务。 */
    fun startManualRefresh() {
        if (manualRefreshInProgress) return
        unconfirmedId = null
        val wm = WorkManager.getInstance(activity)
        // 用户操作优先：自动/补图任务可稍后由调度器恢复，不能让退避中的后台任务锁死按钮。
        wm.cancelUniqueWork(WallpaperWorkNames.APPLY_AUTO)
        wm.cancelUniqueWork(WallpaperWorkNames.APPLY_PERIODIC)
        wm.cancelUniqueWork(WallpaperWorkNames.APPLY_DUAL_COMPLEMENT)
        listOf("a", "b").forEach { slot ->
            wm.cancelUniqueWork(WallpaperWorkNames.prefetchWorkName(slot))
        }
        val prefs = WallpaperPrefs.prefs(activity)
        val generation = WallpaperPrefs.markManualRefreshRequested(prefs)
        resetComplementEnqueueDebounce()
        lastHandledUrgentWorkId = null
        manualRefreshInProgress = true
        binding.progressBar.visibility = View.VISIBLE
        binding.btnUpdate.isEnabled = false
        binding.btnUpdate.text = activity.getString(R.string.status_summoning)
        val request =
            OneTimeWorkRequestBuilder<WallpaperWorker>()
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .setInputData(
                    callbacks.buildWorkInput(
                        isUrgent = true,
                        prefetchSlot = "a",
                        complementLockOnly = false,
                    ),
                )
                .addTag(WallpaperWorkNames.TAG_MANUAL_REFRESH)
                .build()
        currentManualWorkId = request.id
        submittingId = request.id
        WallpaperPrefs.saveActiveManualWorkId(prefs, request.id)
        callbacks.onManualRefreshStarted(request.id, generation)
        val operation = wm.enqueueUniqueWork(
            WallpaperWorkNames.APPLY_URGENT,
            ExistingWorkPolicy.REPLACE,
            request,
        )
        operation.result.addListener(
            {
                if (submittingId == request.id) submittingId = null
                try {
                    operation.result.get()
                    if (currentManualWorkId == request.id) confirmMissingManualWork(request.id)
                } catch (_: Exception) {
                    if (currentManualWorkId == request.id) {
                        endManualWork(request.id)
                        callbacks.onManualRefreshInterrupted()
                    }
                }
            },
            ContextCompat.getMainExecutor(activity),
        )
    }

    fun startOneTimeWork(isUrgent: Boolean, prefetchSlot: String = "a", userInitiated: Boolean = true) {
        if (isUrgent && userInitiated) {
            startManualRefresh()
            return
        }
        val wm = WorkManager.getInstance(activity)
        if (isUrgent) {
            // A delayed first-launch fallback may arrive after the user has already tapped Refresh.
            wm.enqueueUniqueWork(
                WallpaperWorkNames.APPLY_URGENT,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WallpaperWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                    .setInputData(
                        callbacks.buildWorkInput(
                            isUrgent = true,
                            prefetchSlot = prefetchSlot,
                            complementLockOnly = false,
                        ),
                    )
                    .build(),
            )
        } else {
            val constraints =
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            wm.enqueueUniqueWork(
                WallpaperWorkNames.prefetchWorkName(prefetchSlot),
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WallpaperWorker>()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                    .setConstraints(constraints)
                    .setInputData(callbacks.buildWorkInput(isUrgent = false, prefetchSlot = prefetchSlot, complementLockOnly = false))
                    .build(),
            )
        }
    }

    fun resetComplementEnqueueDebounce() {
        lastComplementEnqueueAtMs = 0L
    }

    /**
     * 尝试入队锁屏 complement。
     * @return true 若已在跑或成功入队；false 若写入锁占用或在 debounce 窗口内（caller 勿显示 loading）
     */
    fun tryEnqueueLockComplement(): Boolean {
        if (WallpaperWriteGuard.isWriteInProgress()) return false
        if (isComplementWorkBusy()) return true
        val now = System.currentTimeMillis()
        if (now - lastComplementEnqueueAtMs < COMPLEMENT_ENQUEUE_DEBOUNCE_MS) {
            return false
        }
        lastComplementEnqueueAtMs = now
        lastHandledComplementWorkId = null
        val request =
            OneTimeWorkRequestBuilder<WallpaperWorker>()
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .setInputData(
                    callbacks.buildWorkInput(
                        isUrgent = false,
                        prefetchSlot = "a",
                        complementLockOnly = true,
                    ),
                )
                .addTag(WallpaperWorkNames.TAG_DUAL_COMPLEMENT)
                .build()
        currentComplementWorkId = request.id
        WallpaperPrefs.saveActiveComplementWorkId(WallpaperPrefs.prefs(activity), request.id)
        WorkManager.getInstance(activity).enqueueUniqueWork(
            WallpaperWorkNames.APPLY_DUAL_COMPLEMENT,
            ExistingWorkPolicy.REPLACE,
            request,
        )
        return true
    }

    private fun resetRefreshButton() {
        binding.progressBar.visibility = View.GONE
        binding.btnUpdate.isEnabled = true
        binding.btnUpdate.text = activity.getString(R.string.btn_refresh)
    }

    private fun statusFor(info: WorkInfo): Int =
        when (info.progress.getString(WallpaperWorker.PROGRESS_PHASE)) {
            WallpaperWorker.PHASE_SEARCHING -> R.string.status_searching
            WallpaperWorker.PHASE_DOWNLOADING -> R.string.status_downloading
            WallpaperWorker.PHASE_PROCESSING -> R.string.status_processing
            WallpaperWorker.PHASE_APPLYING -> R.string.status_applying
            WallpaperWorker.PHASE_SAVING -> R.string.status_saving
            else -> R.string.status_summoning
        }

    private companion object {
        const val COMPLEMENT_ENQUEUE_DEBOUNCE_MS = 5_000L
    }
}
