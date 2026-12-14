package com.kuroshimira.nyanpasu

import android.graphics.Bitmap
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.work.SameArtworkUpgrade
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BlockingArtworkUpgradeTest {
    private fun request(target: String) = SameArtworkUpgrade.Request(target, WallpaperRenditions.Upgrade(target, 1, 1), target)

    @Test(timeout = 12_000) fun stuckNativeLoadsReleaseCallerAtCutoffAndRecycleLatePixelsWithoutGrowingQueue() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val requests = listOf(request("home"), request("lock"))
        val release = CountDownLatch(1)
        val entered = CountDownLatch(2)
        val images = requests.associate { it.artwork to Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888) }
        val extraCalls = AtomicInteger()
        try {
            val start = System.nanoTime()
            val selected = SameArtworkUpgrade.collect(ctx, requests, "test", { key ->
                entered.countDown()
                release.await(6, TimeUnit.SECONDS) // actually occupies a worker, no suspension point
                images.getValue(key)
            }, budgetMs = 400)
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertTrue("blocking request bypassed deadline: $elapsed ms", elapsed < 2_000)
            assertEquals(0L, entered.count)
            assertTrue(selected.isEmpty())
            repeat(8) {
                assertTrue(SameArtworkUpgrade.collect(ctx, requests, "test", { extraCalls.incrementAndGet(); null },
                    budgetMs = 400).isEmpty())
            }
            assertEquals("stuck uploads must retain both permits", 0, extraCalls.get())
        } finally { release.countDown() }
        withTimeout(2_000) { while (images.values.any { !it.isRecycled }) delay(5) }
    }

    @Test(timeout = 10_000) fun blockingMirrorCannotDelayOrOverwriteDecodedWinner() = runBlocking {
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val late = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val winner = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            val start = System.nanoTime()
            val actual = SameArtworkUpgrade.raceOriginals(listOf("slow", "healthy"), 15) { route ->
                if (route == "slow") {
                    blocked.countDown()
                    release.await(6, TimeUnit.SECONDS)
                    late
                } else { assertTrue(blocked.await(1, TimeUnit.SECONDS)); winner }
            }
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2_000)
            assertSame(winner, actual)
            assertFalse(winner.isRecycled)
        } finally { release.countDown() }
        withTimeout(2_000) { while (!late.isRecycled) delay(5) }
        assertFalse(winner.isRecycled)
        winner.recycle()
    }
}
