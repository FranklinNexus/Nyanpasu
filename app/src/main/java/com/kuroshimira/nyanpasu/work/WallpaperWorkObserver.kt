package com.kuroshimira.nyanpasu.work
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler

import androidx.lifecycle.LifecycleOwner
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 集中注册 WorkManager LiveData，跟踪 urgent / periodic / prefetch 状态转换。
 */
class WallpaperWorkObserver(
    private val owner: LifecycleOwner,
    private val workManager: WorkManager,
    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun isFinishing(): Boolean
        fun onPrefetchWorkSucceeded()
        fun onApplyUrgentInfosUpdated(infos: List<WorkInfo>)
        fun onAutoApplyInfosUpdated(infos: List<WorkInfo>)
        fun onComplementInfosUpdated(infos: List<WorkInfo>)
        fun onPeriodicInfosUpdated(infos: List<WorkInfo>)
        fun onApplyUrgentFinished(succeeded: Boolean, info: WorkInfo)
        fun onAutoApplyFinished(succeeded: Boolean, info: WorkInfo)
        fun onComplementFinished(succeeded: Boolean, info: WorkInfo)
    }

    private val lastWorkStates = mutableMapOf<String, WorkInfo.State>()

    var lastApplyUrgentInfos: List<WorkInfo> = emptyList()
        private set

    var lastPeriodicInfos: List<WorkInfo> = emptyList()
        private set

    private var lastAlarmAutoApplyInfos: List<WorkInfo> = emptyList()
    private var lastDailyChainInfos: List<WorkInfo> = emptyList()

    var lastAutoApplyInfos: List<WorkInfo> = emptyList()
        private set

    var lastComplementInfos: List<WorkInfo> = emptyList()
        private set

    fun register() {
        observePrefetchWorkCompletion()
        observeManualApplyWork()
        observeAutoApplyWork(WallpaperWorkNames.APPLY_AUTO)
        observeAutoApplyWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN)
        observeAutoApplyWork(WallpaperWorkNames.APPLY_PERIODIC)
        observeComplementWork()
    }

    suspend fun syncOnResume() {
        val wm = workManager
        val applyInfos =
            withContext(Dispatchers.Default) {
                wm.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_URGENT).get()
            }
        val autoInfos =
            withContext(Dispatchers.Default) {
                wm.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_AUTO).get()
            }
        val dailyChainInfos =
            withContext(Dispatchers.Default) {
                wm.getWorkInfosForUniqueWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN).get()
            }
        val complementInfos =
            withContext(Dispatchers.Default) {
                wm.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_DUAL_COMPLEMENT).get()
            }
        val periodicInfos =
            withContext(Dispatchers.Default) {
                wm.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_PERIODIC).get()
            }
        withContext(Dispatchers.Main) {
            if (callbacks.isFinishing()) return@withContext
            lastApplyUrgentInfos = applyInfos
            lastAlarmAutoApplyInfos = autoInfos
            lastDailyChainInfos = dailyChainInfos
            lastAutoApplyInfos = mergeAutoApplyInfos(autoInfos, dailyChainInfos, periodicInfos)
            lastComplementInfos = complementInfos
            lastPeriodicInfos = periodicInfos
            callbacks.onApplyUrgentInfosUpdated(applyInfos)
            callbacks.onAutoApplyInfosUpdated(lastAutoApplyInfos)
            callbacks.onComplementInfosUpdated(complementInfos)
            callbacks.onPeriodicInfosUpdated(periodicInfos)
        }
    }

    suspend fun isApplyWorkBusy(): Boolean {
        val applyInfos =
            withContext(Dispatchers.Default) {
                workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_URGENT).get()
            }
        val autoInfos =
            withContext(Dispatchers.Default) {
                workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_AUTO).get()
            }
        val dailyChainInfos =
            withContext(Dispatchers.Default) {
                workManager.getWorkInfosForUniqueWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN).get()
            }
        val periodicInfos =
            withContext(Dispatchers.Default) {
                workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_PERIODIC).get()
            }
        return WallpaperWorkNames.isApplyUrgentActive(applyInfos) ||
            WallpaperWorkNames.isApplyRunning(
                mergeAutoApplyInfos(autoInfos, dailyChainInfos, periodicInfos),
            )
    }

    fun isApplyWorkBusyCached(): Boolean =
        WallpaperWorkNames.isApplyUrgentActive(lastApplyUrgentInfos) ||
            WallpaperWorkNames.isApplyRunning(lastAutoApplyInfos)

    fun isComplementWorkBusyCached(): Boolean =
        WallpaperWorkNames.isApplyUrgentActive(lastComplementInfos)

    private fun observeComplementWork() {
        workManager.getWorkInfosForUniqueWorkLiveData(WallpaperWorkNames.APPLY_DUAL_COMPLEMENT).observe(owner) { infos ->
            if (callbacks.isFinishing()) return@observe
            lastComplementInfos = infos
            callbacks.onComplementInfosUpdated(infos)
            infos.forEach { info ->
                val key = "${WallpaperWorkNames.APPLY_DUAL_COMPLEMENT}:${info.id}"
                val prev = trackWorkState(key, info.state)
                if (prev != null && !prev.isFinished && info.state.isFinished) {
                    when (info.state) {
                        WorkInfo.State.SUCCEEDED -> callbacks.onComplementFinished(true, info)
                        WorkInfo.State.FAILED -> callbacks.onComplementFinished(false, info)
                        else -> Unit
                    }
                }
            }
        }
    }

    private fun observePrefetchWorkCompletion() {
        listOf("a", "b").forEach { slot ->
            val name = WallpaperWorkNames.prefetchWorkName(slot)
            workManager.getWorkInfosForUniqueWorkLiveData(name).observe(owner) { infos ->
                if (callbacks.isFinishing()) return@observe
                infos.forEach { info ->
                    if (onWorkTransitionToSuccess("$name:${info.id}", info.state)) {
                        callbacks.onPrefetchWorkSucceeded()
                    }
                }
            }
        }
    }

    private fun observeManualApplyWork() {
        val uniqueWorkName = WallpaperWorkNames.APPLY_URGENT
        workManager.getWorkInfosForUniqueWorkLiveData(uniqueWorkName).observe(owner) { infos ->
            if (callbacks.isFinishing()) return@observe
            lastApplyUrgentInfos = infos
            callbacks.onApplyUrgentInfosUpdated(infos)
            infos.forEach { info ->
                val key = "$uniqueWorkName:${info.id}"
                val prev = trackWorkState(key, info.state)
                if (prev != null && !prev.isFinished && info.state.isFinished) {
                    when (info.state) {
                        WorkInfo.State.SUCCEEDED -> callbacks.onApplyUrgentFinished(true, info)
                        WorkInfo.State.FAILED -> callbacks.onApplyUrgentFinished(false, info)
                        else -> Unit
                    }
                }
            }
        }
    }

    private fun observeAutoApplyWork(uniqueWorkName: String) {
        workManager.getWorkInfosForUniqueWorkLiveData(uniqueWorkName).observe(owner) { infos ->
            if (callbacks.isFinishing()) return@observe
            when (uniqueWorkName) {
                WallpaperWorkNames.APPLY_AUTO -> lastAlarmAutoApplyInfos = infos
                AutoWallpaperScheduler.WORK_DAILY_CHAIN -> lastDailyChainInfos = infos
                WallpaperWorkNames.APPLY_PERIODIC -> {
                    lastPeriodicInfos = infos
                    callbacks.onPeriodicInfosUpdated(infos)
                }
            }
            lastAutoApplyInfos =
                mergeAutoApplyInfos(
                    lastAlarmAutoApplyInfos,
                    lastDailyChainInfos,
                    lastPeriodicInfos,
                )
            callbacks.onAutoApplyInfosUpdated(lastAutoApplyInfos)

            infos.forEach { info ->
                val key = "$uniqueWorkName:${info.id}"
                val prev = trackWorkState(key, info.state)
                if (prev != null && !prev.isFinished && info.state.isFinished) {
                    when (info.state) {
                        WorkInfo.State.SUCCEEDED -> callbacks.onAutoApplyFinished(true, info)
                        WorkInfo.State.FAILED -> callbacks.onAutoApplyFinished(false, info)
                        else -> Unit
                    }
                }
            }
        }
    }

    private fun trackWorkState(key: String, state: WorkInfo.State): WorkInfo.State? {
        val prev = lastWorkStates[key]
        if (state.isFinished) {
            lastWorkStates.remove(key)
        } else {
            lastWorkStates[key] = state
        }
        return prev
    }

    /** 仅 RUNNING→SUCCEEDED 时返回 true，忽略冷启动时的历史成功记录。 */
    private fun onWorkTransitionToSuccess(key: String, state: WorkInfo.State): Boolean {
        val prev = trackWorkState(key, state)
        return prev != null && !prev.isFinished && state == WorkInfo.State.SUCCEEDED
    }

    companion object {
        internal fun mergeAutoApplyInfos(vararg sources: List<WorkInfo>): List<WorkInfo> =
            sources.flatMap { it }.distinctBy { it.id }
    }
}
