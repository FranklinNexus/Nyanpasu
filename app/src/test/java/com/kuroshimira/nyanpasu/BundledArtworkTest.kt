package com.kuroshimira.nyanpasu

import android.content.Context
import android.graphics.BitmapFactory
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.kuroshimira.nyanpasu.network.BundledArtwork
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import com.kuroshimira.nyanpasu.search.PepperCarrotSource
import com.kuroshimira.nyanpasu.work.wallpaperDecodeRequest
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
class BundledArtworkTest {
    private val base = "https://www.peppercarrot.com/0_sources/0ther/artworks"
    private val name = "2017-06-23_portrait-of-Pepper_by-David-Revoy.jpg"
    private val full = "$base/hi-res/$name"
    private val thumb = "$base/low-res/$name"

    @Test fun productionWallpaperAndPreviewResolveToSeparateDecodableSizes() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        fun height(path: String): Int = BitmapFactory.Options().let { opts ->
            opts.inJustDecodeBounds = true
            ctx.assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) }
            assertTrue(opts.outWidth > 0)
            opts.outHeight
        }
        val seen = mutableSetOf<String>()
        val paths = mutableSetOf<String>()
        while (true) {
            val url = PepperCarrotSource.fetchBundled { it !in seen }
            if (url.isEmpty()) break
            assertTrue(seen.add(url))
            val small = requireNotNull(PepperCarrotSource.preview(url))
            val original = requireNotNull(BundledArtwork.assetPath(ctx, url)) { url }
            val preview = requireNotNull(BundledArtwork.assetPath(ctx, small)) { small }
            assertTrue(paths.add(original))
            assertTrue(paths.add(preview))
            assertEquals(original.removeSuffix(".webp") + "-thumb.webp", preview)
            assertTrue(height(original) > height(preview))
            assertEquals("file:///android_asset/$original", wallpaperDecodeRequest(ctx, url, 2560).data.toString())
            assertEquals("file:///android_asset/$preview", BundledArtwork.source(ctx, small).toString())
        }
        assertTrue(full in seen)
        val loader = ImageLoader.Builder(ctx).dispatcher(Dispatchers.Unconfined).build()
        try {
            runBlocking {
                val wallpaper = (loader.execute(wallpaperDecodeRequest(ctx, full, 2560)) as SuccessResult).drawable
                val thumbnail = (loader.execute(ImageRequest.Builder(ctx)
                    .data(BundledArtwork.source(ctx, thumb)).size(720, 720).build()) as SuccessResult).drawable
                assertTrue(wallpaper.intrinsicHeight > thumbnail.intrinsicHeight)
            }
        } finally {
            loader.shutdown()
        }
        val different = "$full?other=1"
        assertEquals(different, BundledArtwork.source(ctx, different))
        assertFalse(WallpaperUrlPolicy.isAllowed("file:///android_asset/portrait_reserve/pepper.webp"))
    }

    @Test fun readsManifestAndChecksEachFileOnlyOnceAndNeverMapsAnotherOriginOrAnUnsafePath() {
        var reads = 0
        val checks = mutableListOf<String>()
        val otherHost = full.replace("www.peppercarrot.com", "www.peppercarrot.com.invalid")
        val manifest = """{"$full":"original.webp","$thumb":"../original.webp","$otherHost":"original.webp"}"""
        val index = BundledArtwork.Index({ reads++; manifest }, { checks.add(it); true })
        repeat(2) {
            assertEquals("portrait_reserve/original.webp", index.assetPath(full))
            assertNull(index.assetPath(thumb))
            assertNull(index.assetPath(otherHost))
            assertNull(index.assetPath("$full?other=1"))
        }
        assertEquals(1, reads)
        assertEquals(listOf("portrait_reserve/original.webp"), checks)
    }

    @Test fun malformedManifestMissingAssetAndDamagedWebpLeaveUrlUnmapped() {
        assertNull(BundledArtwork.Index({ "broken" }, { error("unexpected lookup") }).assetPath(full))
        val json = """{"$full":"missing.webp","$thumb":"corrupt.webp"}"""
        // Correct RIFF/WEBP signatures and length, but no decodable WebP frame.
        val corrupt = "RIFF\u000c\u0000\u0000\u0000WEBPabcdefgh".toByteArray(Charsets.ISO_8859_1)
        val index = BundledArtwork.Index({ json }) { path ->
            if (path.endsWith("missing.webp")) throw FileNotFoundException(path)
            BundledArtwork.isWebp(corrupt.inputStream())
        }
        assertNull(index.assetPath(full))
        assertNull(index.assetPath(thumb))
    }
}
