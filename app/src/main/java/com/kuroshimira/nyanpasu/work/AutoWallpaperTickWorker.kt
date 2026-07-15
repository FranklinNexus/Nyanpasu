package com.kuroshimira.nyanpasu.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keeps the periodic clock independent from network, search, download, and wallpaper retries. */
class AutoWallpaperTickWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val prefs = WallpaperPrefs.prefs(applicationContext)
        val expectedScheduleIndex = inputData.getInt(INPUT_SCHEDULE_INDEX, -1)
        val expectedScheduleGeneration = inputData.getLong(INPUT_SCHEDULE_GENERATION, -1L)
        if (!WallpaperPrefs.isAutoUpdateEnabled(prefs) ||
            !WallpaperPrefs.canApplyWallpaper(prefs) ||
            !isCurrentSchedule(
                expectedScheduleIndex = expectedScheduleIndex,
                expectedScheduleGeneration = expectedScheduleGeneration,
                currentScheduleIndex = WallpaperPrefs.readScheduleIndex(prefs),
                currentScheduleGeneration = WallpaperPrefs.readAutoScheduleGeneration(prefs),
            )
        ) {
            Log.d(TAG, "Periodic tick ignored because its schedule is no longer active")
            return Result.success()
        }

        return try {
            val existing =
                withContext(Dispatchers.IO) {
                    WorkManager.getInstance(applicationContext)
                        .getWorkInfosForUniqueWork(WallpaperWorkNames.APPLY_PERIODIC)
                        .get()
                }
            runTick(existing) {
                val operation =
                    AutoWallpaperScheduler.enqueuePeriodicWallpaperWork(
                        applicationContext,
                        expectedScheduleIndex,
                        expectedScheduleGeneration,
                    )
                withContext(Dispatchers.IO) { operation.result.get() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A ticker retry would move the periodic WorkSpec onto exponential backoff and destroy
            // the 6/12/24-hour cadence. A later tick will repair a missed enqueue instead.
            Log.e(TAG, "Periodic tick failed before apply enqueue", e)
            Result.success()
        }
    }

    companion object {
        private const val TAG = "AutoWallpaperTick"
        const val INPUT_SCHEDULE_INDEX = "SCHEDULE_INDEX"
        const val INPUT_SCHEDULE_GENERATION = "SCHEDULE_GENERATION"

        internal fun shouldEnqueuePeriodicApply(existing: List<WorkInfo>): Boolean =
            existing.none { it.state == WorkInfo.State.RUNNING }

        internal fun isCurrentSchedule(
            expectedScheduleIndex: Int,
            expectedScheduleGeneration: Long,
            currentScheduleIndex: Int,
            currentScheduleGeneration: Long,
        ): Boolean =
            expectedScheduleIndex > 0 &&
                expectedScheduleGeneration >= 0L &&
                expectedScheduleIndex == currentScheduleIndex &&
                expectedScheduleGeneration == currentScheduleGeneration

        internal suspend fun runTick(
            existing: List<WorkInfo>,
            enqueue: suspend () -> Unit,
        ): Result {
            if (!shouldEnqueuePeriodicApply(existing)) {
                Log.d(TAG, "Periodic apply still running; current tick is already satisfied")
                return Result.success()
            }
            return try {
                enqueue()
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Periodic apply enqueue failed; keeping ticker cadence", e)
                Result.success()
            }
        }
    }
}
