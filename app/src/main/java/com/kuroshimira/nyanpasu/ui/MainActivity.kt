package com.kuroshimira.nyanpasu.ui

import com.kuroshimira.nyanpasu.R
import com.kuroshimira.nyanpasu.network.NetworkStatus
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.wallpaper.WallpaperHistory
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperTargetMode
import com.kuroshimira.nyanpasu.wallpaper.WallpaperWriteGuard
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import android.app.WallpaperManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import androidx.work.Data
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var workBindings: MainActivityWorkBindings
    private lateinit var scheduleUi: ScheduleUiController
    private lateinit var wallpaperUi: WallpaperUiController
    private val tagsMap = linkedMapOf<String, Boolean>()

    private val previewState = WallpaperPreviewState(homeState = 1, lockState = 0)
    private var r18Mode = 0

    private lateinit var mascot: MascotController
    private lateinit var tagChips: TagChipController
    private lateinit var preview: PreviewController
    private lateinit var statusHint: StatusHintController
    private lateinit var styleSlider: StyleSliderBinding
    private val foregroundSync = ForegroundWallpaperSync()

    private val refreshWork get() = workBindings.refreshWork
    private val prefetchCoordinator get() = workBindings.prefetchCoordinator
    private val workObserver get() = workBindings.workObserver

    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_NO
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.tvPortraitArtCredit.movementMethod = android.text.method.LinkMovementMethod.getInstance()
        statusHint = StatusHintController(this, binding)

        WallpaperHistory.ensureLoaded(this)

        scheduleUi =
            ScheduleUiController(
                activity = this,
                binding = binding,
                callbacks =
                    object : ScheduleUiController.Callbacks {
                        override fun homeState(): Int = previewState.homeState
                        override fun lockState(): Int = previewState.lockState
                        override fun onColdStartRefillPrefetch() =
                            prefetchCoordinator.refillEmptySlots(force = true)
                        override fun onPrefsChangedInvalidatePrefetch() {
                            preview.dismissManualPreview()
                            prefetchCoordinator.invalidatePrefetchSlots()
                            prefetchCoordinator.refillEmptySlots(force = true)
                        }
                        override fun onRequestAutoUpdatePermissions() =
                            AppPermissions.requestAutoUpdateIfNeeded(this@MainActivity)
                    },
            )

        mascot = MascotController(this, binding)

        workBindings =
            MainActivityWorkBindings(
                activity = this,
                binding = binding,
                scope = lifecycleScope,
                previewState = previewState,
                preview = { preview },
                statusHint = { statusHint },
                workInputBuilder = { urgent, slot, complement -> buildWallpaperWorkInput(urgent, slot, complement) },
                syncStoredWallpapersToSystem = { syncStoredWallpapersToSystem() },
                reconcileDualWallpaperUi = { reconcileDualWallpaperUi() },
            )
        workBindings.wire(owner = this)

        preview =
            PreviewController(
                activity = this,
                binding = binding,
                scope = lifecycleScope,
                state = previewState,
            )
        wallpaperUi =
            WallpaperUiController(
                activity = this,
                binding = binding,
                scope = lifecycleScope,
                previewState = previewState,
                preview = { preview },
                onFirstLaunchComplete = { prefetchCoordinator.ensureInitialWallpaper() },
            )
        tagChips =
            TagChipController(
                activity = this,
                binding = binding,
                tagsMap = tagsMap,
                tagResponses = mascot.tagResponses,
                onSpeak = { mascot.speak(it) },
                onTagsChanged = { scheduleUi.refreshAfterPrefsChanged() },
                bounceAnimate = { wallpaperUi.bounceAnimate(it) },
            )

        preview.setupAspectRatio()
        preview.bindPreviewSwitch {
            if (refreshWork.manualRefreshInProgress) return@bindPreviewSwitch
            if (preview.toggleDualPreviewIfPossible()) {
                binding.ivPreview.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            } else {
                wallpaperUi.bounceAnimate(binding.previewCard)
            }
        }

        val prefs = WallpaperPrefs.prefs(this)
        previewState.homeState = prefs.getInt(WallpaperPrefs.KEY_HOME_STATE, 1)
        previewState.lockState = prefs.getInt(WallpaperPrefs.KEY_LOCK_STATE, 0)
        binding.seekBarStyle.progress = prefs.getInt(WallpaperPrefs.KEY_STYLE, WallpaperPrefs.DEFAULT_STYLE)
        binding.switchDaily.isChecked = prefs.getBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, false)

        r18Mode = prefs.getInt(WallpaperPrefs.KEY_R18_MODE, 0)
        when (r18Mode) {
            0 -> binding.toggleGroupMode.check(R.id.btnModeSafe)
            1 -> binding.toggleGroupMode.check(R.id.btnModeR18)
            2 -> binding.toggleGroupMode.check(R.id.btnModeMix)
        }
        wallpaperUi.showArtworkPreferences(binding.seekBarStyle.progress)

        scheduleUi.updateInfoText(WallpaperPrefs.readScheduleIndex(prefs))
        wallpaperUi.updateToggleButtons()
        tagChips.restoreFromPrefs(prefs)
        prefetchCoordinator.migrateIfNeeded()
        preview.loadPreview()

        bindControls(prefs)
        wallpaperUi.cleanExpiredHistory()
        if (binding.switchDaily.isChecked) {
            AppPermissions.requestAutoUpdateIfNeeded(this, userInitiated = false)
        }
        wallpaperUi.showWelcomeDialogIfNeeded()
        WallpaperWorkNames.cancelLegacyApplyWorks(this)
        scheduleUi.refreshOnColdStart()

        if (!WallpaperPrefs.isFirstLaunch(prefs) && !prefetchCoordinator.hasAppliedWallpaper()) {
            prefetchCoordinator.ensureInitialWallpaper()
        }
        reconcileDualWallpaperUi()

        lifecycleScope.launch {
            delay(800)
            mascot.speak(getString(R.string.mascot_greeting))
            mascot.scheduleRandomSpeech()
        }
    }

    private fun bindControls(prefs: android.content.SharedPreferences) {
        wallpaperUi.installPressFeedback(
            binding.ivLogo,
            binding.btnUpdate,
            binding.btnToggleHome,
            binding.btnToggleLock,
            binding.btnUndo,
            binding.btnSave,
        )
        binding.ivLogo.setOnClickListener {
            wallpaperUi.bounceAnimate(it)
            mascot.onLogoClick()
        }
        binding.tvScheduleInfo.setOnClickListener { scheduleUi.showScheduleDialog() }

        styleSlider = StyleSliderBinding(
            binding.seekBarStyle, prefs, wallpaperUi::showArtworkPreferences, scheduleUi::refreshAfterPrefsChanged,
        )

        binding.etTagInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                val text = binding.etTagInput.text.toString().trim()
                if (text.isNotEmpty()) {
                    tagChips.addChip(text, false)
                    tagChips.saveToPrefs()
                    binding.etTagInput.text?.clear()
                }
                return@setOnEditorActionListener true
            }
            false
        }

        binding.switchDaily.setOnCheckedChangeListener { _, isChecked ->
            scheduleUi.updateInfoText(WallpaperPrefs.readScheduleIndex(prefs))
            if (isChecked) {
                if (previewState.homeState == 0 && previewState.lockState == 0) {
                    binding.switchDaily.isChecked = false
                    Toast.makeText(this, getString(R.string.toast_auto_need_target), Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
                prefs.edit().putBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, true).apply()
                AppPermissions.requestAutoUpdateIfNeeded(this)
                scheduleUi.reportResult(AutoWallpaperScheduler.schedule(this))
            } else {
                prefs.edit().putBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, false).apply()
                AutoWallpaperScheduler.cancelScheduling(this)
            }
        }

        binding.toggleGroupMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            binding.toggleGroupMode.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            when (checkedId) {
                R.id.btnModeSafe -> {
                    r18Mode = 0
                    mascot.speak(getString(R.string.mascot_safe_mode))
                }
                R.id.btnModeMix -> {
                    r18Mode = 2
                    mascot.speak(getString(R.string.mascot_mix_mode))
                }
                R.id.btnModeR18 -> {
                    r18Mode = 1
                    mascot.speak(getString(R.string.mascot_nsfw_mode))
                }
            }
            prefs.edit().putInt(WallpaperPrefs.KEY_R18_MODE, r18Mode).apply()
            wallpaperUi.showArtworkPreferences(binding.seekBarStyle.progress)
            scheduleUi.refreshAfterPrefsChanged()
        }

        binding.btnUpdate.setOnClickListener {
            wallpaperUi.bounceAnimate(it)
            if (previewState.homeState == 0 && previewState.lockState == 0) {
                statusHint.showManualFailure(RefreshHint(getString(R.string.hint_need_target), getString(R.string.refresh_need_target)))
                return@setOnClickListener
            }
            if (!NetworkStatus.isConnected(this)) {
                val prefs = WallpaperPrefs.prefs(this)
                val reserveAllowed = com.kuroshimira.nyanpasu.search.InteractiveSourceSearch.permitsPortraitReserve(
                    prefs.getInt(WallpaperPrefs.KEY_R18_MODE, 0), WallpaperPrefs.readTags(prefs).first,
                )
                if (!reserveAllowed && !com.kuroshimira.nyanpasu.work.BackgroundPrefetchScheduler.hasPreparedForTargets(this)) {
                    statusHint.showManualFailure(RefreshHint(getString(R.string.hint_offline), getString(R.string.refresh_offline)))
                    return@setOnClickListener
                }
            }
            foregroundSync.allowRetry()
            refreshWork.startManualRefresh()
        }

        binding.btnToggleHome.setOnClickListener {
            wallpaperUi.bounceAnimate(it)
            val prevHome = previewState.homeState
            val prevLock = previewState.lockState
            previewState.homeState = (previewState.homeState + 1) % 3
            prefs.edit().putInt(WallpaperPrefs.KEY_HOME_STATE, previewState.homeState).apply()
            wallpaperUi.updateToggleButtons()
            scheduleUi.refreshAfterPrefsChanged()
            val enteredDual =
                WallpaperTargetMode.isDualMode(previewState.homeState, previewState.lockState) &&
                    !WallpaperTargetMode.isDualMode(prevHome, prevLock)
            handleTargetModeChanged()
            val dual = WallpaperTargetMode.isDualMode(previewState.homeState, previewState.lockState)
            if (previewState.homeState > 0 && !enteredDual && !dual) {
                if (!preview.applyCurrentVisibleToTarget(WallpaperManager.FLAG_SYSTEM)) {
                    statusHint.show(getString(R.string.status_target_waiting_for_preview))
                }
            }
        }
        binding.btnToggleLock.setOnClickListener {
            wallpaperUi.bounceAnimate(it)
            val prevHome = previewState.homeState
            val prevLock = previewState.lockState
            previewState.lockState = (previewState.lockState + 1) % 3
            prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, previewState.lockState).apply()
            wallpaperUi.updateToggleButtons()
            scheduleUi.refreshAfterPrefsChanged()
            val enteredDual =
                WallpaperTargetMode.isDualMode(previewState.homeState, previewState.lockState) &&
                    !WallpaperTargetMode.isDualMode(prevHome, prevLock)
            handleTargetModeChanged()
            val dual = WallpaperTargetMode.isDualMode(previewState.homeState, previewState.lockState)
            if (previewState.lockState > 0 && !enteredDual && !dual) {
                if (!preview.applyCurrentVisibleToTarget(WallpaperManager.FLAG_LOCK)) {
                    statusHint.show(getString(R.string.status_target_waiting_for_preview))
                }
            }
        }
        binding.btnUndo.setOnClickListener {
            wallpaperUi.bounceAnimate(it)
            wallpaperUi.undoWallpaper()
        }
        binding.btnSave.setOnClickListener {
            wallpaperUi.bounceAnimate(it)
            if (AppPermissions.requestStorageForSaveIfNeeded(this)) {
                wallpaperUi.saveCurrentToGallery()
            }
        }
    }

    private fun currentTagArrays(): Pair<Array<String>, Array<String>> {
        val strict = tagsMap.filter { it.value }.keys.toTypedArray()
        val soft = tagsMap.filter { !it.value }.keys.toTypedArray()
        return strict to soft
    }

    private fun currentPrefetchFingerprint(): String {
        val (strict, soft) = currentTagArrays()
        return WallpaperPrefs.prefetchSnapshotFingerprint(
            styleValue = binding.seekBarStyle.progress,
            r18Mode = r18Mode,
            homeState = previewState.homeState,
            lockState = previewState.lockState,
            strictTags = strict,
            softTags = soft,
        )
    }

    /** 根据磁盘/WorkManager 状态刷新双图 loading 提示，避免锁屏已换但 UI 仍转圈。 */
    internal fun reconcileDualWallpaperUi() {
        if (!WallpaperTargetMode.isDualMode(previewState.homeState, previewState.lockState)) {
            statusHint.clear()
            return
        }
        WallpaperFiles.dropLockIfSameAsHome(this)
        preview.loadPreview()

        if (WallpaperFiles.isDualWallpaperComplete(this)) {
            statusHint.clear()
            syncStoredWallpapersToSystem()
            return
        }

        if (refreshWork.isComplementWorkBusy()) {
            statusHint.show(getString(R.string.status_dual_in_progress))
            return
        }

        if (refreshWork.manualRefreshInProgress ||
            refreshWork.isApplyWorkBusy() ||
            WallpaperWriteGuard.isWriteInProgress()
        ) {
            statusHint.clear()
            return
        }
        if (WallpaperPrefs.isDualComplementCooldown(WallpaperPrefs.prefs(this))) {
            statusHint.show(getString(R.string.status_dual_need_refresh))
            return
        }
        if (!NetworkStatus.isConnected(this)) {
            statusHint.show(getString(R.string.status_dual_need_refresh))
            return
        }
        if (!WallpaperFiles.hasHomeWallpaper(this)) {
            statusHint.show(getString(R.string.status_dual_need_refresh))
            return
        }

        when {
            refreshWork.tryEnqueueLockComplement() ->
                statusHint.show(getString(R.string.status_dual_in_progress))
            refreshWork.isComplementWorkBusy() ->
                statusHint.show(getString(R.string.status_dual_in_progress))
            else ->
                statusHint.clear()
        }
    }

    private fun syncStoredWallpapersToSystem() {
        val targetHomeState = previewState.homeState
        val targetLockState = previewState.lockState
        lifecycleScope.launch {
            foregroundSync.syncIfNeeded(this@MainActivity, targetHomeState, targetLockState)
        }
    }

    private fun handleTargetModeChanged() {
        foregroundSync.allowRetry()
        WallpaperModeTransition.onTargetChanged(
            this,
            previewState.homeState,
            previewState.lockState,
        )
        refreshWork.resetComplementEnqueueDebounce()
        reconcileDualWallpaperUi()
    }

    private fun buildWallpaperWorkInput(
        isUrgent: Boolean,
        prefetchSlot: String,
        complementLockOnly: Boolean = false,
    ): Data {
        val (strictTags, softTags) = currentTagArrays()
        val builder =
            Data.Builder()
                .putInt("STYLE_VALUE", binding.seekBarStyle.progress)
                .putStringArray("STRICT_TAGS", strictTags)
                .putStringArray("SOFT_TAGS", softTags)
                .putInt("HOME_STATE", previewState.homeState)
                .putInt("LOCK_STATE", previewState.lockState)
                .putInt("R18_MODE", r18Mode)
                .putBoolean("IS_URGENT", isUrgent)
                .putBoolean("COMPLEMENT_LOCK_ONLY", complementLockOnly)
                .putString("BUFFER_SLOT", prefetchSlot)
        if (!isUrgent) {
            builder.putString("PREFETCH_FINGERPRINT", currentPrefetchFingerprint())
        }
        return builder.build()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val result = AppPermissions.handleResult(this, requestCode, grantResults)
        if (result == PermissionResult.STORAGE_GRANTED && this::wallpaperUi.isInitialized) {
            wallpaperUi.saveCurrentToGallery()
        }
    }

    override fun onResume() {
        super.onResume()
        foregroundSync.onResume()
        if (this::binding.isInitialized && this::workBindings.isInitialized) {
            AppPermissions.completePendingAutoUpdateSetupOnResume(this)
            lifecycleScope.launch {
                if (this@MainActivity::scheduleUi.isInitialized && binding.switchDaily.isChecked) {
                    scheduleUi.reconcileOnResume()
                }
                workObserver.syncOnResume()
                prefetchCoordinator.migrateIfNeeded()
                preview.loadPreview()
                syncStoredWallpapersToSystem()
                reconcileDualWallpaperUi()
                val prefs = WallpaperPrefs.prefs(this@MainActivity)
                if (WallpaperPrefs.consumePendingAutoFailure(prefs)) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.error_download_failed),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                if (!WallpaperPrefs.isFirstLaunch(prefs)) {
                    val applyBusy =
                        refreshWork.isApplyWorkBusy() ||
                            refreshWork.manualRefreshInProgress ||
                            WallpaperWriteGuard.isWriteInProgress()
                    if (!applyBusy) {
                        prefetchCoordinator.maybeApplyToPreview()
                    }
                    if (!refreshWork.isApplyWorkBusy() && !WallpaperWriteGuard.isWriteInProgress()) {
                        prefetchCoordinator.refillEmptySlots()
                    }
                }
            }
        }
    }

    override fun onPause() {
        foregroundSync.onPause()
        if (this::preview.isInitialized) preview.dismissManualPreview()
        if (this::styleSlider.isInitialized) styleSlider.flush()
        super.onPause()
    }

    override fun onDestroy() {
        refreshWork.stopStatusRecovery()
        if (this::preview.isInitialized) preview.clearPreviewBitmap()
        if (this::mascot.isInitialized) mascot.destroy()
        super.onDestroy()
    }
}
