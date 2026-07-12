package com.kuroshimira.nyanpasu

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.schedule.BootReceiver
import com.kuroshimira.nyanpasu.schedule.ScheduleResult
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import java.util.concurrent.TimeUnit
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
        val result = AutoWallpaperScheduler.reconcileOnResume(context)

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
