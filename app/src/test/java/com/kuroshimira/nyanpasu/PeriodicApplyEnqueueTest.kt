package com.kuroshimira.nyanpasu

import android.content.Context
import android.os.Looper
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.kuroshimira.nyanpasu.schedule.AutoWallpaperScheduler
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import com.kuroshimira.nyanpasu.work.WallpaperWorkNames
import com.kuroshimira.nyanpasu.work.WallpaperWorker
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeriodicApplyEnqueueTest {
    @Test
    fun schedulerDeliversOriginalSettingsToThePeriodicApplyWorker() {
        val context = RuntimeEnvironment.getApplication() as Context
        val prefs = WallpaperPrefs.prefs(context)
        prefs.edit().clear().putInt(WallpaperPrefs.KEY_STYLE, 71).commit()
        val fingerprint = WallpaperPrefs.prefetchSnapshotFingerprint(prefs)
        val manualGeneration = WallpaperPrefs.markManualRefreshRequested(prefs)
        val delivered = CompletableFuture<Data>()
        val executor = SynchronousExecutor()
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? {
                if (workerClassName != WallpaperWorker::class.java.name ||
                    WallpaperWorkNames.TAG_AUTO_PERIODIC_APPLY !in workerParameters.tags
                ) return null
                return object : Worker(appContext, workerParameters) {
                    override fun doWork(): Result {
                        delivered.complete(inputData)
                        return Result.success()
                    }
                }
            }
        }
        val config = Configuration.Builder().setExecutor(executor).setTaskExecutor(executor).setWorkerFactory(factory).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        try {
            AutoWallpaperScheduler.enqueuePeriodicWallpaperWork(context, 1, 0L).result.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            val input = delivered.get(5, TimeUnit.SECONDS)
            assertEquals(fingerprint, input.getString(WallpaperWorker.INPUT_PERIODIC_FINGERPRINT))
            assertEquals(manualGeneration, input.getLong(WallpaperWorker.INPUT_PERIODIC_MANUAL_GENERATION, -1L))
        } finally {
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }
}
