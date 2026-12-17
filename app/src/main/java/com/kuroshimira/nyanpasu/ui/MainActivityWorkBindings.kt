package com.kuroshimira.nyanpasu.ui

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import com.kuroshimira.nyanpasu.work.PrefetchCoordinator
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import com.kuroshimira.nyanpasu.work.WallpaperWorkObserver
import kotlinx.coroutines.CoroutineScope
import java.util.UUID

/** MainActivity 的 WorkManager / 预取 / Refresh  wiring，减轻 Activity 体积。 */
internal class MainActivityWorkBindings(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val scope: CoroutineScope,
    private val previewState: WallpaperPreviewState,
    private val preview: () -> PreviewController,
    private val statusHint: () -> StatusHintController,
    private val workInputBuilder: (isUrgent: Boolean, prefetchSlot: String, complementLockOnly: Boolean) -> Data,
    private val syncStoredWallpapersToSystem: () -> Unit,
    private val reconcileDualWallpaperUi: () -> Unit,
) {
    lateinit var refreshWork: RefreshWorkController
        private set
    lateinit var prefetchCoordinator: PrefetchCoordinator
        private set
    lateinit var workObserver: WallpaperWorkObserver
        private set
    private var previewProgress: LiveData<WorkInfo?>? = null

    fun wire(owner: LifecycleOwner) {
        refreshWork =
            RefreshWorkController(
                activity = activity,
                binding = binding,
                workObserver = { workObserver },
                callbacks =
                    object : RefreshWorkController.Callbacks {
                        override fun isFinishing(): Boolean = activity.isFinishing || activity.isDestroyed
                        override fun onManualRefreshStarted(id: UUID, generation: Long) {
                            statusHint().beginManualRefresh()
                            preview().beginManualPreview(id, generation)
                            previewProgress?.removeObservers(owner)
                            // Only this ordered, per-request stream may offer pictures. The
                            // aggregate onResume query can arrive behind newer candidate updates.
                            previewProgress = WorkManager.getInstance(activity).getWorkInfoByIdLiveData(id).also { live ->
                                live.observe(owner) { info ->
                                    if (info?.state == WorkInfo.State.RUNNING && info.id == id) {
                                        preview().manualPreviewProgress(id, info.progress)
                                    }
                                }
                            }
                        }
                        override fun onManualRefreshEnded(id: UUID, applied: WallpaperApplyResult?) {
                            previewProgress?.removeObservers(owner)
                            previewProgress = null
                            val accepted = if (previewState.isPreviewingHome) applied?.homeOk else applied?.lockOk
                            preview().finishManualPreview(id, accepted == true)
                        }

                        override fun buildWorkInput(
                            isUrgent: Boolean,
                            prefetchSlot: String,
                            complementLockOnly: Boolean,
                        ) = workInputBuilder(isUrgent, prefetchSlot, complementLockOnly)

                        override fun onManualRefreshInterrupted() =
                            statusHint().showManualFailure(RefreshHint(activity.getString(R.string.hint_interrupted), activity.getString(R.string.refresh_interrupted)))

                        override fun onManualStatusUnavailable() {
                            preview().loadPreview()
                            statusHint().show(RefreshHint(activity.getString(R.string.hint_status_unknown), activity.getString(R.string.refresh_status_unknown)))
                        }

                        private fun showAcceptedPreview(outcome: WallpaperJobOutcome) {
                            previewState.isPreviewingHome = outcome.applyResult.homeOk
                            preview().loadPreview()
                        }

                        override fun onManualUrgentSuccess(outcome: WallpaperJobOutcome) {
                            showAcceptedPreview(outcome)
                            statusHint().clear()
                            Toast.makeText(
                                activity,
                                activity.getString(R.string.toast_wallpaper_applied),
                                Toast.LENGTH_SHORT,
                            ).show()
                            reconcileDualWallpaperUi()
                        }

                        override fun onManualUrgentFailure(outcome: WallpaperJobOutcome) {
                            statusHint().showManualFailure(activity.refreshFailureMessage(outcome))
                            if (outcome.hasAcceptedTarget) showAcceptedPreview(outcome)
                        }

                        override fun onBackgroundUrgentFinished(outcome: WallpaperJobOutcome) {
                            if (outcome.hasAcceptedTarget) showAcceptedPreview(outcome)
                            if (outcome.ok) {
                                statusHint().clear()
                                syncStoredWallpapersToSystem()
                            } else if (outcome.hasAcceptedTarget) {
                                statusHint().show(activity.refreshFailureMessage(outcome))
                                return
                            }
                            reconcileDualWallpaperUi()
                        }

                        override fun onLockComplementFinished(succeeded: Boolean) {
                            preview().loadPreview()
                            val prefs = WallpaperPrefs.prefs(activity)
                            if (succeeded) {
                                statusHint().clear()
                                syncStoredWallpapersToSystem()
                            } else {
                                WallpaperPrefs.setDualComplementCooldown(prefs)
                                statusHint().show(activity.getString(R.string.status_dual_need_refresh))
                            }
                        }

                        override fun onAutoApplyFinished(outcome: WallpaperJobOutcome) {
                            showAcceptedPreview(outcome)
                            if (outcome.ok) statusHint().clear() else statusHint().show(activity.refreshFailureMessage(outcome))
                        }

                        override fun refillPrefetchSlots() =
                            prefetchCoordinator.refillEmptySlots(force = true)
                    },
            )

        prefetchCoordinator =
            PrefetchCoordinator(
                context = activity,
                scope = scope,
                callbacks =
                    object : PrefetchCoordinator.Callbacks {
                        override fun enqueuePrefetch(slot: String) =
                            refreshWork.startOneTimeWork(isUrgent = false, prefetchSlot = slot)

                        override fun enqueueUrgentDownload() =
                            refreshWork.startOneTimeWork(isUrgent = true, userInitiated = false)

                        override fun enqueueLockComplement() {
                            refreshWork.tryEnqueueLockComplement()
                        }

                        override fun reloadPreview(homeAccepted: Boolean) {
                            previewState.isPreviewingHome = homeAccepted
                            preview().loadPreview()
                        }

                        override fun onWallpaperApplyFailed(message: String) {
                            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                        }
                    },
            )

        workObserver =
            WallpaperWorkObserver(
                owner = owner,
                workManager = WorkManager.getInstance(activity),
                callbacks =
                    object : WallpaperWorkObserver.Callbacks {
                        override fun isFinishing(): Boolean = activity.isFinishing
                        override fun onPrefetchWorkSucceeded() {
                            if (refreshWork.manualRefreshInProgress ||
                                refreshWork.isApplyWorkBusy() ||
                                refreshWork.isComplementWorkBusy() ||
                                WallpaperWriteGuard.isWriteInProgress()
                            ) {
                                return
                            }
                            prefetchCoordinator.maybeApplyToPreview()
                        }
                        override fun onApplyUrgentInfosUpdated(infos: List<WorkInfo>) {
                            refreshWork.updateBusyState()
                            refreshWork.reconcileRefreshButton(infos)
                        }
                        override fun onAutoApplyInfosUpdated(infos: List<WorkInfo>) {
                            refreshWork.updateBusyState()
                        }
                        override fun onComplementInfosUpdated(infos: List<WorkInfo>) {
                            refreshWork.updateBusyState()
                            refreshWork.reconcileComplementWork(infos)
                            if (!refreshWork.isComplementWorkBusy()) {
                                reconcileDualWallpaperUi()
                            }
                        }
                        override fun onPeriodicInfosUpdated(infos: List<WorkInfo>) {
                            refreshWork.updateBusyState()
                        }
                        override fun onApplyUrgentFinished(succeeded: Boolean, info: WorkInfo) =
                            refreshWork.handleApplyUrgentFinished(succeeded, info)
                        override fun onAutoApplyFinished(succeeded: Boolean, info: WorkInfo) =
                            refreshWork.handleAutoApplyFinished(info)
                        override fun onComplementFinished(succeeded: Boolean, info: WorkInfo) =
                            refreshWork.handleComplementFinished(succeeded, info)
                    },
            )
        workObserver.register()
    }
}
