package com.kuroshimira.nyanpasu.ui

import android.view.View
import android.widget.Toast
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
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import com.kuroshimira.nyanpasu.work.WallpaperWorkObserver
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 手动 Refresh / urgent 队列的按钮状态与 WorkManager 入队。 */
class RefreshWorkController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val workObserver: () -> WallpaperWorkObserver,
    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun isFinishing(): Boolean
        fun buildWorkInput(isUrgent: Boolean, prefetchSlot: String, complementLockOnly: Boolean): Data
        fun manualFailureMessage(outcome: WallpaperJobOutcome): String
        fun onManualUrgentSuccess()
        fun onManualUrgentFailure(outcome: WallpaperJobOutcome)
        fun onBackgroundUrgentFinished(succeeded: Boolean)
        fun onLockComplementFinished(succeeded: Boolean)
        fun onAutoApplyFinished(succeeded: Boolean)
        fun refillPrefetchSlots()
    }

    var manualRefreshInProgress = false
        private set

    private var lastHandledUrgentWorkId: UUID? = null
    private var currentManualWorkId: UUID? = null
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
            binding.btnUpdate.text = activity.getString(R.string.status_summoning)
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
            if (manualRefreshInProgress) {
                manualRefreshInProgress = false
                resetRefreshButton()
            }
            return
        }
        currentManualWorkId = activeId
        val activeInfos = manualInfos.filter { it.id == activeId }
        if (activeInfos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }) {
            val active =
                activeInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    ?: activeInfos.first { it.state == WorkInfo.State.ENQUEUED }
            if (!manualRefreshInProgress) {
                manualRefreshInProgress = true
                binding.progressBar.visibility = View.VISIBLE
                binding.btnUpdate.isEnabled = false
            }
            binding.btnUpdate.text = activity.getString(statusFor(active))
            return
        }
        activeInfos.firstOrNull { it.state.isFinished }?.let { info ->
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> handleApplyUrgentFinished(true, info)
                WorkInfo.State.FAILED -> handleApplyUrgentFinished(false, info)
                WorkInfo.State.CANCELLED -> {
                    lastHandledUrgentWorkId = info.id
                    manualRefreshInProgress = false
                    currentManualWorkId = null
                    WallpaperPrefs.clearActiveManualWorkId(prefs)
                    resetRefreshButton()
                }
                else -> Unit
            }
            return
        }
        if (activeInfos.isEmpty() && WallpaperPrefs.isActiveManualWorkStale(prefs)) {
            currentManualWorkId = null
            manualRefreshInProgress = false
            WallpaperPrefs.clearActiveManualWorkId(prefs)
            resetRefreshButton()
            return
        }
        // enqueue 与 LiveData 首次发射之间可能短暂无记录；保留 active id，等待下一次状态。
        manualRefreshInProgress = true
        binding.progressBar.visibility = View.VISIBLE
        binding.btnUpdate.isEnabled = false
        binding.btnUpdate.text = activity.getString(R.string.status_summoning)
    }

    fun handleApplyUrgentFinished(succeeded: Boolean, info: WorkInfo) {
        if (info.id == lastHandledUrgentWorkId) return
        val prefs = WallpaperPrefs.prefs(activity)
        val isManualJob = info.tags.contains(WallpaperWorkNames.TAG_MANUAL_REFRESH)
        if (isManualJob) {
            val activeId =
                currentManualWorkId
                    ?: WallpaperPrefs.readActiveManualWorkId(prefs)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            if (activeId != null && info.id != activeId) return
            lastHandledUrgentWorkId = info.id
            currentManualWorkId = null
            WallpaperPrefs.saveLastHandledUrgentWorkId(prefs, info.id)
            WallpaperPrefs.clearActiveManualWorkId(prefs)
            val outcome = WallpaperJobOutcome.fromWorkData(info.outputData)
            val jobSucceeded = succeeded && outcome.ok
            manualRefreshInProgress = false
            resetRefreshButton()
            if (jobSucceeded) {
                callbacks.onManualUrgentSuccess()
                callbacks.refillPrefetchSlots()
            } else {
                Toast.makeText(activity, callbacks.manualFailureMessage(outcome), Toast.LENGTH_LONG).show()
                callbacks.onManualUrgentFailure(outcome)
                if (outcome.applyResult.homeOk) callbacks.refillPrefetchSlots()
            }
            return
        }
        lastHandledUrgentWorkId = info.id
        callbacks.onBackgroundUrgentFinished(succeeded)
        if (succeeded) callbacks.refillPrefetchSlots()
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
        callbacks.onLockComplementFinished(succeeded)
        if (succeeded) callbacks.refillPrefetchSlots()
    }

    fun handleAutoApplyFinished(succeeded: Boolean, info: WorkInfo) {
        if (info.id == lastHandledAutoWorkId) return
        lastHandledAutoWorkId = info.id
        callbacks.onAutoApplyFinished(succeeded)
        if (succeeded) callbacks.refillPrefetchSlots()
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
        val wm = WorkManager.getInstance(activity)
        // 用户操作优先：自动/补图任务可稍后由调度器恢复，不能让退避中的后台任务锁死按钮。
        wm.cancelUniqueWork(WallpaperWorkNames.APPLY_AUTO)
        wm.cancelUniqueWork(WallpaperWorkNames.APPLY_PERIODIC)
        wm.cancelUniqueWork(WallpaperWorkNames.APPLY_DUAL_COMPLEMENT)
        listOf("a", "b").forEach { slot ->
            wm.cancelUniqueWork(WallpaperWorkNames.prefetchWorkName(slot))
        }
        WallpaperPrefs.markManualRefreshRequested(WallpaperPrefs.prefs(activity))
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
        val prefs = WallpaperPrefs.prefs(activity)
        WallpaperPrefs.saveActiveManualWorkId(prefs, request.id)
        val operation = wm.enqueueUniqueWork(
            WallpaperWorkNames.APPLY_URGENT,
            ExistingWorkPolicy.REPLACE,
            request,
        )
        operation.result.addListener(
            {
                try {
                    operation.result.get()
                } catch (_: Exception) {
                    if (currentManualWorkId == request.id) {
                        currentManualWorkId = null
                        manualRefreshInProgress = false
                        WallpaperPrefs.clearActiveManualWorkId(prefs)
                        resetRefreshButton()
                        Toast.makeText(activity, R.string.error_download_failed, Toast.LENGTH_LONG).show()
                    }
                }
            },
            ContextCompat.getMainExecutor(activity),
        )
    }

    fun startOneTimeWork(isUrgent: Boolean, prefetchSlot: String = "a", userInitiated: Boolean = true) {
        val wm = WorkManager.getInstance(activity)
        if (isUrgent) {
            if (userInitiated) {
                startManualRefresh()
                return
            }
            lastHandledUrgentWorkId = null
            wm.enqueueUniqueWork(
                WallpaperWorkNames.APPLY_URGENT,
                ExistingWorkPolicy.REPLACE,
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
