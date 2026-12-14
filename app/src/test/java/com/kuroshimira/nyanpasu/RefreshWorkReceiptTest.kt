package com.kuroshimira.nyanpasu

import androidx.appcompat.app.AppCompatActivity
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.testing.WorkManagerTestInitHelper
import com.kuroshimira.nyanpasu.databinding.ActivityMainBinding
import com.kuroshimira.nyanpasu.ui.RefreshWorkController
import com.kuroshimira.nyanpasu.wallpaper.WallpaperApplyResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefreshWorkReceiptTest {
    private fun controller(
        activity: AppCompatActivity,
        binding: ActivityMainBinding,
        onAuto: (WallpaperJobOutcome) -> Unit = {},
        refill: () -> Unit = {},
        onPreviewEnd: (WallpaperApplyResult?) -> Unit = {},
        onFailure: (WallpaperJobOutcome) -> Unit = { error("unexpected manual failure") },
    ) = RefreshWorkController(activity, binding, { error("not observing") },
            object : RefreshWorkController.Callbacks {
                override fun isFinishing() = false
                override fun onManualRefreshStarted(id: UUID, generation: Long) = Unit
                override fun onManualRefreshEnded(id: UUID, applied: WallpaperApplyResult?) = onPreviewEnd(applied)
                override fun buildWorkInput(isUrgent: Boolean, prefetchSlot: String, complementLockOnly: Boolean) = Data.EMPTY
                override fun onManualRefreshInterrupted() = Unit
                override fun onManualUrgentSuccess(outcome: WallpaperJobOutcome) = error("unexpected success")
                override fun onManualUrgentFailure(outcome: WallpaperJobOutcome) = onFailure(outcome)
                override fun onBackgroundUrgentFinished(outcome: WallpaperJobOutcome) = error("unexpected background urgent apply")
                override fun onLockComplementFinished(succeeded: Boolean) = error("unexpected complement")
                override fun onAutoApplyFinished(outcome: WallpaperJobOutcome) = onAuto(outcome)
                override fun refillPrefetchSlots() = refill()
            })

    @Test fun missingWorkRowReleasesRefreshWithoutAnotherWorkEvent() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        WorkManagerTestInitHelper.initializeTestWorkManager(activity)
        try {
            val binding = ActivityMainBinding.inflate(activity.layoutInflater)
            val controller = controller(activity, binding)
            val prefs = WallpaperPrefs.prefs(activity)
            WallpaperPrefs.saveActiveManualWorkId(prefs, UUID.randomUUID())
            controller.reconcileRefreshButton(emptyList())
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(controller.manualRefreshInProgress)
            assertTrue(binding.btnUpdate.isEnabled)
            assertNull(WallpaperPrefs.readActiveManualWorkId(prefs))
        } finally {
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }

    @Test fun partialManualRefreshPassesTheActualScreenReceiptToThePreview() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val ended = mutableListOf<WallpaperApplyResult?>()
        val failed = mutableListOf<WallpaperJobOutcome>()
        val controller = controller(activity, binding, onPreviewEnd = { ended.add(it) }, onFailure = { failed.add(it) })
        for (applied in listOf(WallpaperApplyResult(false, true), WallpaperApplyResult(true, false))) {
            val id = UUID.randomUUID()
            WallpaperPrefs.saveActiveManualWorkId(WallpaperPrefs.prefs(activity), id)
            val outcome = WallpaperJobOutcome(ok = false, applyResult = applied)
            controller.reconcileRefreshButton(listOf(WorkInfo(id, WorkInfo.State.FAILED,
                setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH), outputData = outcome.toWorkData())))
            assertEquals(applied, ended.last())
            assertEquals(outcome, failed.last())
        }
    }

    @Test fun manualSupersessionClearsBusyStateAndOnlyAnActualAutoApplyRefreshesThePreview() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val observed = mutableListOf<WallpaperJobOutcome>()
        var refills = 0
        val controller = controller(activity, binding, { observed.add(it) }, { refills++ })
        val id = UUID.randomUUID()
        val manual = setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH)
        val prefs = WallpaperPrefs.prefs(activity)
        WallpaperPrefs.saveActiveManualWorkId(prefs, id)
        controller.reconcileRefreshButton(listOf(WorkInfo(id, WorkInfo.State.RUNNING, manual)))
        assertTrue(controller.manualRefreshInProgress)
        val stale = WallpaperJobOutcome.superseded(WallpaperApplyResult(true, false)).toWorkData()
        controller.reconcileRefreshButton(listOf(WorkInfo(id, WorkInfo.State.SUCCEEDED, manual, outputData = stale)))
        assertFalse(controller.manualRefreshInProgress)
        assertTrue(binding.btnUpdate.isEnabled)
        assertNull(WallpaperPrefs.readActiveManualWorkId(prefs))
        controller.handleAutoApplyFinished(WorkInfo(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, emptySet(), outputData = stale))
        controller.handleAutoApplyFinished(WorkInfo(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, emptySet()))
        controller.handleAutoApplyFinished(WorkInfo(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, emptySet(),
            outputData = WallpaperJobOutcome.networkUnavailable().toWorkData()))
        assertTrue(observed.isEmpty())
        assertEquals(0, refills)
        for (state in listOf(WorkInfo.State.FAILED, WorkInfo.State.SUCCEEDED)) {
            val partial = WallpaperJobOutcome(ok = false, applyResult = WallpaperApplyResult(false, true))
            val info = WorkInfo(UUID.randomUUID(), state, emptySet(), outputData = partial.toWorkData())
            controller.handleAutoApplyFinished(info)
            controller.handleAutoApplyFinished(info)
            assertEquals(partial, observed.last())
        }
        assertEquals(2, observed.size)
        assertEquals(2, refills)
    }
}
