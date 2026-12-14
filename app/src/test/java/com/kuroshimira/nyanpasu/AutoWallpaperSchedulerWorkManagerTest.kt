package com.kuroshimira.nyanpasu

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.schedule.BootReceiver
import com.kuroshimira.nyanpasu.schedule.ScheduleResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.wallpaper.WallpaperFiles
import com.kuroshimira.nyanpasu.work.AutoWallpaperTickWorker
import com.kuroshimira.nyanpasu.work.BackgroundPrefetchScheduler
import com.kuroshimira.nyanpasu.work.WallpaperJobOutcome
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoWallpaperSchedulerWorkManagerTest {

    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        WallpaperPrefs.prefs(context).edit().clear().commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        workManager = WorkManager.getInstance(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        WorkManagerTestInitHelper.closeWorkDatabase()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @Test
    fun coldStart_preservesExistingSixHourPeriodicWork() {
        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.schedule(context)
        val before = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        AutoWallpaperScheduler.scheduleIfEnabled(context)
        val after = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertEquals(before.id, after.id)
        assertEquals(before.nextScheduleTimeMillis, after.nextScheduleTimeMillis)
        assertTrue(after.generation > before.generation)
        assertEquals(
            TimeUnit.HOURS.toMillis(6),
            after.periodicityInfo?.repeatIntervalMillis,
        )
        assertEquals(TimeUnit.HOURS.toMillis(6), after.initialDelayMillis)
        assertEquals(NetworkType.NOT_REQUIRED, after.constraints.requiredNetworkType)
        assertTrue(after.tags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC_TICK))
        assertEquals(1, after.tags.count { it == WallpaperWorkNames.TAG_AUTO_PERIODIC_TICK })
    }

    @Test
    fun explicitChangeFromSixToTwelveHours_updatesPeriodicInterval() {
        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.schedule(context)
        val sixHourWork = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        WallpaperPrefs.prefs(context).edit()
            .putInt(WallpaperPrefs.KEY_SCHEDULE_INDEX, 2)
            .commit()
        AutoWallpaperScheduler.scheduleIfEnabled(context)
        val twelveHourWork = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertNotEquals(sixHourWork.id, twelveHourWork.id)
        assertEquals(
            TimeUnit.HOURS.toMillis(12),
            twelveHourWork.periodicityInfo?.repeatIntervalMillis,
        )
        assertEquals(2, WallpaperPrefs.readScheduledIndex(WallpaperPrefs.prefs(context)))
    }

    @Test
    fun dailyFallback_initialDelayIsWithinOneDay() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        enableAutoUpdate(scheduleIndex = 0)

        AutoWallpaperScheduler.scheduleIfEnabled(context)
        val dailyWork = activeWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN)

        assertTrue(dailyWork.initialDelayMillis >= TimeUnit.MINUTES.toMillis(1))
        assertTrue(dailyWork.initialDelayMillis <= TimeUnit.DAYS.toMillis(1))
    }

    @Test
    fun exactPermissionRevokedOnResume_restoresDailyFallbackChain() {
        enableAutoUpdate(scheduleIndex = 0)
        assertEquals(ScheduleResult.DAILY_ALARM, AutoWallpaperScheduler.schedule(context))

        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val result = runBlocking { AutoWallpaperScheduler.reconcileOnResume(context) }

        assertEquals(ScheduleResult.DAILY_FALLBACK_CHAIN, result)
        assertTrue(activeWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN).initialDelayMillis > 0L)
    }

    @Test
    fun dailyExactAlarm_allowsIdleWithoutPublishingSystemAlarmClock() {
        enableAutoUpdate(scheduleIndex = 0)

        assertEquals(ScheduleResult.DAILY_ALARM, AutoWallpaperScheduler.schedule(context))

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val scheduled = shadowOf(alarmManager).scheduledAlarms.single { it.isAllowWhileIdle }
        assertNull(scheduled.alarmClockInfo)
        assertNull(alarmManager.nextAlarmClock)
    }

    @Test
    fun wallClockChange_replacesDailyFallbackTick() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        enableAutoUpdate(scheduleIndex = 0)
        AutoWallpaperScheduler.schedule(context)
        val before = activeWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_TIME_CHANGED))
        val after = activeWork(AutoWallpaperScheduler.WORK_DAILY_CHAIN)

        assertNotEquals(before.id, after.id)
    }

    @Test
    fun timezoneChange_doesNotResetPeriodicAnchor() {
        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.schedule(context)
        val before = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_TIMEZONE_CHANGED))
        val after = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertEquals(before.id, after.id)
        assertEquals(before.generation, after.generation)
        assertEquals(before.nextScheduleTimeMillis, after.nextScheduleTimeMillis)
    }

    @Test
    fun cancelScheduling_clearsMarkerAndCancelsPeriodicWork() {
        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.schedule(context)

        AutoWallpaperScheduler.cancelScheduling(context)

        val infos = workManager.getWorkInfosForUniqueWork(AutoWallpaperScheduler.WORK_PERIODIC).get()
        assertTrue(infos.none { !it.state.isFinished })
        assertEquals(null, WallpaperPrefs.readScheduledIndex(WallpaperPrefs.prefs(context)))
    }

    @Test
    fun coldStart_migratesLegacyPeriodicWallpaperWorkerWithoutResettingAnchor() {
        enableAutoUpdate(scheduleIndex = 1)
        WallpaperPrefs.markScheduledIndex(WallpaperPrefs.prefs(context), 1)
        val legacy =
            PeriodicWorkRequestBuilder<WallpaperWorker>(6, TimeUnit.HOURS)
                .setInitialDelay(6, TimeUnit.HOURS)
                .addTag(WallpaperWorkNames.TAG_AUTO_PERIODIC)
                .build()
        workManager.enqueueUniquePeriodicWork(
            AutoWallpaperScheduler.WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            legacy,
        ).result.get()
        val before = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        AutoWallpaperScheduler.scheduleIfEnabled(context)
        val migrated = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertEquals(before.id, migrated.id)
        assertEquals(before.nextScheduleTimeMillis, migrated.nextScheduleTimeMillis)
        assertTrue(migrated.generation > before.generation)
        assertTrue(migrated.tags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC_TICK))
    }

    @Test
    fun resume_preservesHealthyPeriodicAnchor() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.schedule(context)
        val before = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        val result = AutoWallpaperScheduler.reconcileOnResume(context)
        val after = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertEquals(ScheduleResult.PERIODIC, result)
        assertEquals(before.id, after.id)
        assertEquals(before.nextScheduleTimeMillis, after.nextScheduleTimeMillis)
        assertTrue(after.generation > before.generation)
    }

    @Test
    fun resume_repairsMissingPeriodicTicker() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)

        val result = AutoWallpaperScheduler.reconcileOnResume(context)
        val repaired = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertEquals(ScheduleResult.PERIODIC, result)
        assertTrue(repaired.tags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC_TICK))
        assertEquals(
            TimeUnit.HOURS.toMillis(6),
            repaired.periodicityInfo?.repeatIntervalMillis,
        )
    }

    @Test
    fun resume_replacesCancelledPeriodicTicker() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.schedule(context)
        val cancelled = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)
        workManager.cancelUniqueWork(AutoWallpaperScheduler.WORK_PERIODIC).result.get()

        AutoWallpaperScheduler.reconcileOnResume(context)
        val repaired = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)

        assertNotEquals(cancelled.id, repaired.id)
        assertTrue(repaired.tags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC_TICK))
    }

    @Test
    fun staleDailyAlarm_isIgnoredAfterSwitchToPeriodicMode() {
        enableAutoUpdate(scheduleIndex = 1)

        AutoWallpaperScheduler.onDailyAlarmFired(context)

        val infos = workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_AUTO).get()
        assertTrue(infos.none { !it.state.isFinished })
    }

    @Test
    fun periodicApply_enqueueReplacesStaleBackoffWork() {
        val stale =
            OneTimeWorkRequestBuilder<WallpaperWorker>()
                .setInitialDelay(1, TimeUnit.DAYS)
                .addTag(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY)
                .build()
        workManager.enqueueUniqueWork(
            WallpaperWorkNames.APPLY_PERIODIC,
            ExistingWorkPolicy.REPLACE,
            stale,
        ).result.get()

        enableAutoUpdate(scheduleIndex = 1)
        AutoWallpaperScheduler.enqueuePeriodicWallpaperWork(
            context,
            expectedScheduleIndex = 1,
            expectedScheduleGeneration =
                WallpaperPrefs.readAutoScheduleGeneration(WallpaperPrefs.prefs(context)),
        ).result.get()
        val replacement =
            workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_PERIODIC).get()
                .single { it.id != stale.id }

        assertNotEquals(stale.id, replacement.id)
        assertTrue(replacement.tags.contains(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY))
    }

    @Test
    fun offlinePeriodicRetriesAreBoundedAndStopIfPreferencesChange() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).setActiveNetworkInfo(null)
        val prefs = WallpaperPrefs.prefs(context)
        // A required tag cannot be satisfied by the general-purpose bundled illustrations.
        WallpaperPrefs.saveTagEntries(prefs, listOf(WallpaperPrefs.TagEntry("soccer", true)))
        val originalStyle = prefs.getInt(WallpaperPrefs.KEY_STYLE, WallpaperPrefs.DEFAULT_STYLE)
        val original = workDataOf(
            "IS_AUTO" to true, "IS_URGENT" to true,
            AutoWallpaperTickWorker.INPUT_SCHEDULE_INDEX to 1,
            AutoWallpaperTickWorker.INPUT_SCHEDULE_GENERATION to WallpaperPrefs.readAutoScheduleGeneration(prefs),
            WallpaperWorker.INPUT_PERIODIC_FINGERPRINT to WallpaperPrefs.prefetchSnapshotFingerprint(prefs),
            WallpaperWorker.INPUT_PERIODIC_MANUAL_GENERATION to WallpaperPrefs.readManualRefreshGeneration(prefs),
        )
        suspend fun attempt(number: Int) = TestListenableWorkerBuilder<WallpaperWorker>(context)
            .setTags(listOf(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY))
            .setInputData(original)
            .setRunAttemptCount(number)
            .build().doWork()

        assertEquals(ListenableWorker.Result.retry(), attempt(1))
        assertTrue(attempt(2) is ListenableWorker.Result.Failure)
        prefs.edit().putInt(WallpaperPrefs.KEY_STYLE, originalStyle + 1).commit()
        assertEquals(ListenableWorker.Result.success(), attempt(1))
        prefs.edit().putInt(WallpaperPrefs.KEY_STYLE, originalStyle).commit()
        WallpaperPrefs.markManualRefreshRequested(prefs)
        assertEquals(ListenableWorker.Result.success(), attempt(1))
    }

    @Test
    fun exhaustedOfflineApplyLeavesOneConnectedRefillPerMissingSlot() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).setActiveNetworkInfo(null)
        val prefs = WallpaperPrefs.prefs(context)
        WallpaperPrefs.saveTagEntries(prefs, listOf(WallpaperPrefs.TagEntry("soccer", true)))
        val fp = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        WallpaperFiles.clearPrefetchBuffers(context)
        val expired = WallpaperFiles.bufferFile(context, "a")
        expired.writeBytes(byteArrayOf(1))
        expired.setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(3))
        WallpaperPrefs.saveBufferSourceUrl(prefs, "a", "https://example.com/old.jpg", fp)
        val input = workDataOf(
            "IS_AUTO" to true, "IS_URGENT" to true,
            AutoWallpaperTickWorker.INPUT_SCHEDULE_INDEX to 1,
            AutoWallpaperTickWorker.INPUT_SCHEDULE_GENERATION to WallpaperPrefs.readAutoScheduleGeneration(prefs),
            WallpaperWorker.INPUT_PERIODIC_FINGERPRINT to fp,
            WallpaperWorker.INPUT_PERIODIC_MANUAL_GENERATION to WallpaperPrefs.readManualRefreshGeneration(prefs),
        )
        suspend fun attempt(number: Int) = TestListenableWorkerBuilder<WallpaperWorker>(context)
            .setTags(listOf(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY)).setInputData(input)
            .setRunAttemptCount(number).build().doWork()
        fun reservations() = listOf("a", "b").map { activeWork(WallpaperWorkNames.prefetchWorkName(it)) }

        assertEquals(ListenableWorker.Result.retry(), attempt(0))
        val waiting = reservations()
        assertTrue(waiting.all { it.constraints.requiredNetworkType == NetworkType.CONNECTED })
        assertFalse(expired.exists())
        assertNull(WallpaperPrefs.readBufferSourceUrl(prefs, "a"))
        assertTrue(attempt(2) is ListenableWorker.Result.Failure)
        assertEquals(waiting.map { it.id }, reservations().map { it.id })
    }

    @Test
    fun queuedPrefetchWithEarlierPreferencesChecksLiveTargetAndConnectivity() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        val prefs = WallpaperPrefs.prefs(context)
        WallpaperFiles.clearPrefetchBuffers(context)
        shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).setActiveNetworkInfo(null)
        val original = workDataOf("BUFFER_SLOT" to "a", "PREFETCH_FINGERPRINT" to WallpaperPrefs.prefetchSnapshotFingerprint(prefs))
        suspend fun attempt() = TestListenableWorkerBuilder<WallpaperWorker>(context).setInputData(original).build().doWork()
        prefs.edit().putInt(WallpaperPrefs.KEY_STYLE, 50).commit()
        assertEquals(ListenableWorker.Result.retry(), attempt())
        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        assertEquals(ListenableWorker.Result.retry(), attempt())
        prefs.edit().putInt(WallpaperPrefs.KEY_HOME_STATE, 0).putInt(WallpaperPrefs.KEY_LOCK_STATE, 0).commit()
        assertEquals(ListenableWorker.Result.success(), attempt())
        assertFalse(WallpaperFiles.bufferFile(context, "a").exists())
    }

    @Test
    fun readyHomeSlotDoesNotSatisfyAnIndependentTaggedLockComplement() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        val prefs = WallpaperPrefs.prefs(context)
        WallpaperPrefs.saveTagEntries(prefs, listOf(WallpaperPrefs.TagEntry("soccer", true)))
        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).setActiveNetworkInfo(null)
        WallpaperFiles.homeFile(context).writeBytes(byteArrayOf(1))
        WallpaperFiles.lockFile(context).delete()
        WallpaperFiles.bufferFile(context, "a").writeBytes(byteArrayOf(2))
        WallpaperPrefs.saveBufferSourceUrl(prefs, "a", "https://example.com/reserved", WallpaperPrefs.prefetchSnapshotFingerprint(prefs))
        val outcome = TestListenableWorkerBuilder<WallpaperWorker>(context)
            .setInputData(workDataOf("IS_URGENT" to false, "BUFFER_SLOT" to "a", "COMPLEMENT_LOCK_ONLY" to true))
            .build().doWork()
        assertEquals(ListenableWorker.Result.failure(WallpaperJobOutcome.networkUnavailable().toWorkData()), outcome)
        assertTrue(WallpaperFiles.bufferFile(context, "a").isFile)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun offlinePeriodicWorkerAppliesIndependentReservesAndQueuesBothRefills() = runBlocking {
        enableAutoUpdate(scheduleIndex = 1)
        shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).setActiveNetworkInfo(null)
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        val fp = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        WallpaperFiles.homeFile(context).delete()
        WallpaperFiles.lockFile(context).delete()
        fun reserve(slot: String, color: Int): ByteArray {
            val image = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
            image.eraseColor(color)
            val file = WallpaperFiles.bufferFile(context, slot)
            try { WallpaperFiles.saveBitmapSafely(context, image, file.name) } finally { image.recycle() }
            WallpaperPrefs.saveBufferSourceUrl(prefs, slot, "https://example.com/$slot", fp)
            return file.readBytes()
        }
        val home = reserve("a", android.graphics.Color.BLACK)
        val lock = reserve("b", android.graphics.Color.WHITE)
        val worker = TestListenableWorkerBuilder<WallpaperWorker>(context)
            .setTags(listOf(WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY))
            .setInputData(workDataOf(
                "IS_AUTO" to true, "IS_URGENT" to true,
                AutoWallpaperTickWorker.INPUT_SCHEDULE_INDEX to 1,
                AutoWallpaperTickWorker.INPUT_SCHEDULE_GENERATION to WallpaperPrefs.readAutoScheduleGeneration(prefs),
                WallpaperWorker.INPUT_PERIODIC_FINGERPRINT to fp,
                WallpaperWorker.INPUT_PERIODIC_MANUAL_GENERATION to WallpaperPrefs.readManualRefreshGeneration(prefs),
            )).build()
        val result = worker.doWork() as ListenableWorker.Result.Success
        val receipt = WallpaperJobOutcome.fromWorkData(result.outputData)
        assertTrue(receipt.ok && receipt.applyResult.homeOk && receipt.applyResult.lockOk)
        org.junit.Assert.assertArrayEquals(home, WallpaperFiles.homeFile(context).readBytes())
        org.junit.Assert.assertArrayEquals(lock, WallpaperFiles.lockFile(context).readBytes())
        for (slot in listOf("a", "b")) {
            assertNull(WallpaperPrefs.readBufferFingerprint(prefs, slot))
            assertEquals(NetworkType.CONNECTED, activeWork(WallpaperWorkNames.prefetchWorkName(slot)).constraints.requiredNetworkType)
        }
    }

    @Test
    fun upgradeQueuesOneConnectedReservationPerScreenWithoutOpeningTheAppOrChangingItsClock() {
        enableAutoUpdate(scheduleIndex = 1)
        assertNull(BackgroundPrefetchScheduler.refillDualAfterUpgrade(context))
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit().putInt(WallpaperPrefs.KEY_LOCK_STATE, 2).commit()
        AutoWallpaperScheduler.scheduleIfEnabled(context)
        val currentClock = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)
        requireNotNull(BackgroundPrefetchScheduler.refillDualAfterUpgrade(context)).result.get()
        val pending = listOf("a", "b").map { activeWork(WallpaperWorkNames.prefetchWorkName(it)) }
        assertTrue(pending.all { it.constraints.requiredNetworkType == NetworkType.CONNECTED })
        requireNotNull(BackgroundPrefetchScheduler.refillDualAfterUpgrade(context)).result.get()
        assertEquals(pending.map { it.id }, listOf("a", "b").map { activeWork(WallpaperWorkNames.prefetchWorkName(it)).id })
        val sameClock = activeWork(AutoWallpaperScheduler.WORK_PERIODIC)
        assertEquals(currentClock.id, sameClock.id)
        assertEquals(currentClock.nextScheduleTimeMillis, sameClock.nextScheduleTimeMillis)
        prefs.edit().putBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, false).commit()
        assertNull(BackgroundPrefetchScheduler.refillDualAfterUpgrade(context))
    }

    @Test
    fun cancelScheduling_alsoCancelsPeriodicApply() {
        val request =
            OneTimeWorkRequestBuilder<AutoWallpaperTickWorker>()
                .setInitialDelay(1, TimeUnit.DAYS)
                .build()
        workManager.enqueueUniqueWork(
            WallpaperWorkNames.APPLY_PERIODIC,
            ExistingWorkPolicy.REPLACE,
            request,
        ).result.get()

        AutoWallpaperScheduler.cancelScheduling(context)

        val infos = workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_PERIODIC).get()
        assertTrue(infos.none { !it.state.isFinished })
    }

    @Test
    fun scheduleIfDisabled_preservesManualRefreshWork() {
        val manualWork = enqueueManualRefreshWork()

        AutoWallpaperScheduler.scheduleIfEnabled(context)

        assertEquals(manualWork.id, activeWork(WallpaperWorkNames.APPLY_URGENT).id)
    }

    @Test
    fun scheduleIfNoTarget_cancelsManualRefreshWork() {
        WallpaperPrefs.prefs(context).edit()
            .putBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, true)
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 0)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 0)
            .commit()
        enqueueManualRefreshWork()

        AutoWallpaperScheduler.scheduleIfEnabled(context)

        val infos = workManager.getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_URGENT).get()
        assertTrue(infos.none { !it.state.isFinished })
    }

    @Test
    fun exactAlarmSecurityException_returnsFalseForFallback() {
        val scheduled = AutoWallpaperScheduler.tryScheduleExactAlarm {
            throw SecurityException("permission revoked")
        }

        assertFalse(scheduled)
    }

    private fun enableAutoUpdate(scheduleIndex: Int) {
        WallpaperPrefs.prefs(context).edit()
            .putBoolean(WallpaperPrefs.KEY_DAILY_ENABLED, true)
            .putInt(WallpaperPrefs.KEY_HOME_STATE, 1)
            .putInt(WallpaperPrefs.KEY_LOCK_STATE, 0)
            .putInt(WallpaperPrefs.KEY_SCHEDULE_INDEX, scheduleIndex)
            .commit()
    }

    private fun enqueueManualRefreshWork() =
        OneTimeWorkRequestBuilder<WallpaperWorker>()
            .addTag(WallpaperWorkNames.TAG_MANUAL_REFRESH)
            .build()
            .also { request ->
                workManager.enqueueUniqueWork(
                    WallpaperWorkNames.APPLY_URGENT,
                    ExistingWorkPolicy.REPLACE,
                    request,
                ).result.get()
            }

    private fun activeWork(uniqueName: String): WorkInfo =
        workManager.getWorkInfosForUniqueWork(uniqueName).get()
            .single { !it.state.isFinished }
}
