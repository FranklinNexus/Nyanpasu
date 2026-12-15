package com.kuroshimira.nyanpasu

import androidx.appcompat.app.AppCompatActivity
import androidx.work.Data
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import androidx.work.WorkManager
import com.google.common.util.concurrent.ListenableFuture
import java.time.Duration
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
    private class StatusReply : CompletableFuture<WorkInfo?>(), ListenableFuture<WorkInfo?> {
        override fun addListener(listener: Runnable, executor: Executor) {
            whenComplete { _, _ -> executor.execute(listener) }
        }
    }
    private fun controller(
        activity: AppCompatActivity,
        binding: ActivityMainBinding,
        onAuto: (WallpaperJobOutcome) -> Unit = {},
        refill: () -> Unit = {},
        onPreviewEnd: (WallpaperApplyResult?) -> Unit = {},
        onFailure: (WallpaperJobOutcome) -> Unit = { error("unexpected manual failure") },
        read: (UUID) -> ListenableFuture<WorkInfo?> = { WorkManager.getInstance(activity).getWorkInfoById(it) },
        unknown: () -> Unit = { error("unexpected missing status") },
        success: () -> Unit = { error("unexpected success") },
    ) = RefreshWorkController(activity, binding, { error("not observing") },
            object : RefreshWorkController.Callbacks {
                override fun isFinishing() = false
                override fun onManualRefreshStarted(id: UUID, generation: Long) = Unit
                override fun onManualRefreshEnded(id: UUID, applied: WallpaperApplyResult?) = onPreviewEnd(applied)
                override fun buildWorkInput(isUrgent: Boolean, prefetchSlot: String, complementLockOnly: Boolean) = Data.EMPTY
                override fun onManualRefreshInterrupted() = Unit
                override fun onManualStatusUnavailable() = unknown()
                override fun onManualUrgentSuccess(outcome: WallpaperJobOutcome) = success()
                override fun onManualUrgentFailure(outcome: WallpaperJobOutcome) = onFailure(outcome)
                override fun onBackgroundUrgentFinished(outcome: WallpaperJobOutcome) = error("unexpected background urgent apply")
                override fun onLockComplementFinished(succeeded: Boolean) = error("unexpected complement")
                override fun onAutoApplyFinished(outcome: WallpaperJobOutcome) = onAuto(outcome)
                override fun refillPrefetchSlots() = refill()
            }, read)

    @Test fun failedStatusReadRetriesTheSameIdAndAcceptsItsReceipt() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val id = UUID.randomUUID()
        WallpaperPrefs.saveActiveManualWorkId(WallpaperPrefs.prefs(activity), id)
        val requests = mutableListOf<UUID>()
        var successes = 0
        val sut = controller(activity, binding, read = { key ->
            requests.add(key)
            StatusReply().also { f ->
                if (requests.size == 1) f.completeExceptionally(IllegalStateException("temporary read failure"))
                else f.complete(WorkInfo(key, WorkInfo.State.SUCCEEDED, setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH),
                    outputData = WallpaperJobOutcome(true, WallpaperApplyResult(homeOk = true)).toWorkData()))
            }
        }, success = { successes++ })
        sut.reconcileRefreshButton(emptyList())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(listOf(id, id), requests)
        assertEquals(1, successes)
        assertTrue(binding.btnUpdate.isEnabled)
    }

    @Test fun unansweredQueriesReleaseRefreshAndIgnoreLateReplies() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val id = UUID.randomUUID()
        WallpaperPrefs.saveActiveManualWorkId(WallpaperPrefs.prefs(activity), id)
        val pending = mutableListOf<StatusReply>()
        var failures = 0
        val sut = controller(activity, binding, read = { StatusReply().also { pending.add(it) } },
            unknown = { failures++ })
        sut.reconcileRefreshButton(emptyList())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(12))
        assertEquals(3, pending.size)
        assertEquals(1, failures)
        assertTrue(binding.btnUpdate.isEnabled)
        val next = UUID.randomUUID()
        WallpaperPrefs.saveActiveManualWorkId(WallpaperPrefs.prefs(activity), next)
        sut.reconcileRefreshButton(listOf(WorkInfo(next, WorkInfo.State.RUNNING, setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH))))
        pending.forEach { it.complete(null) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(next.toString(), WallpaperPrefs.readActiveManualWorkId(WallpaperPrefs.prefs(activity)))
        assertTrue(sut.manualRefreshInProgress)
    }

    @Test fun aLateTerminalObservationStillShowsTheWallpaperWhenNoNewRefreshWasRequested() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val binding = ActivityMainBinding.inflate(activity.layoutInflater)
        val id = UUID.randomUUID()
        WallpaperPrefs.saveActiveManualWorkId(WallpaperPrefs.prefs(activity), id)
        var unknown = 0
        var successes = 0
        val sut = controller(activity, binding, read = { throw IllegalStateException("database unavailable") },
            unknown = { unknown++ }, success = { successes++ })
        sut.reconcileRefreshButton(emptyList())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(1, unknown)
        assertTrue(binding.btnUpdate.isEnabled)
        val receipt = WorkInfo(id, WorkInfo.State.SUCCEEDED, setOf(WallpaperWorkNames.TAG_MANUAL_REFRESH),
            outputData = WallpaperJobOutcome(true, WallpaperApplyResult(homeOk = true)).toWorkData())
        repeat(2) { sut.reconcileRefreshButton(listOf(receipt)) }
        assertEquals(1, successes)
    }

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
