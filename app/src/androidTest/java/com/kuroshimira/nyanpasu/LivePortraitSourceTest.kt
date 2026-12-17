package com.kuroshimira.nyanpasu

import android.graphics.drawable.BitmapDrawable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.request.SuccessResult
import com.kuroshimira.nyanpasu.network.NetworkImageLoader
import com.kuroshimira.nyanpasu.search.WallhavenSearchClient
import com.kuroshimira.nyanpasu.wallpaper.ImageProcessor
import com.kuroshimira.nyanpasu.wallpaper.WallpaperImageFingerprint
import com.kuroshimira.nyanpasu.work.wallpaperDecodeRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with the instrumentation argument livePortrait=true. Never writes the system wallpaper. */
@RunWith(AndroidJUnit4::class)
class LivePortraitSourceTest {
    @Test fun downloadTwoDistinctPortraitsOnCurrentNetwork() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePortrait") == "true")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val seen = mutableSetOf<String>()
        val hashes = mutableListOf<WallpaperImageFingerprint>()
        val sizes = mutableListOf<String>()
        repeat(4) {
            if (hashes.size == 2) return@repeat
            val url = WallhavenSearchClient.fetch { it !in seen }
            if (url.isEmpty() || !seen.add(url)) return@repeat
            val result = NetworkImageLoader.forApp(ctx).execute(wallpaperDecodeRequest(ctx, url, ImageProcessor.maxDownloadDimension(ctx)))
            val bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@repeat
            try {
                assertTrue("Decoded portrait: ${bitmap.width} x ${bitmap.height}", bitmap.width >= 1080 && bitmap.height >= 1920)
                val fingerprint = WallpaperImageFingerprint.fromBitmap(bitmap)
                if (hashes.none { it.isNear(fingerprint) }) {
                    hashes.add(fingerprint)
                    sizes.add("${bitmap.width}x${bitmap.height}")
                }
            } finally { bitmap.recycle() }
        }
        android.util.Log.i("NyanpasuLiveTest", "Wallhaven decoded distinct portraits: ${sizes.joinToString()}; candidates=${seen.size}")
        assertEquals("distinct original pictures decoded; attempted ${seen.size}", 2, hashes.size)
    }
}
