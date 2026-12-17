package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import com.kuroshimira.nyanpasu.search.BooruPoolClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WallpaperRenditionsTest {
    private val cdn = "https://i.pximg.net"
    private val date = "2024/05/02/03/04/05"
    private val original = "/img-original/img/$date/124_p2.png"
    private val master = "/img-master/img/$date/124_p2_master1200.jpg"

    @Before fun resetHealth() = EndpointHealthTracker.resetForTests()

    @Test fun pixivUsesTheSamePageForPreviewRegularAndOriginalWithBoundedAttempts() {
        for (input in listOf(cdn + original, cdn + master)) {
            assertEquals("$cdn/c/540x540_70$master", WallpaperRenditions.thumbnail(input))
        }
        val regular = cdn + master
        assertEquals(listOf(regular), WallpaperRenditions.manualCandidates(cdn + original, false, 1))
        assertEquals(listOf(regular, cdn + original), WallpaperRenditions.manualCandidates(cdn + original, false, 2))
        val viaProxy = WallpaperRenditions.manualCandidates(cdn + original, true, 3)
        assertEquals("https://i.pixiv.re$master", viaProxy.first())
        assertTrue(viaProxy.any { it.endsWith(original) })
        assertTrue(viaProxy.none { "/c/" in it })
    }

    @Test fun knownRegularRetainsActualOriginalExtensionAndIgnoresCrossPageMetadata() {
        WallpaperRenditions.rememberPixivOriginal(cdn + master, cdn + original)
        WallpaperRenditions.rememberPixivOriginal(cdn + master, cdn + original.replace("_p2", "_p3"))
        assertEquals(listOf(cdn + master, cdn + original), WallpaperRenditions.manualCandidates(cdn + master, false, 2))
        assertEquals(cdn + original, WallpaperRenditions.upgradeAfter(cdn + master, cdn + master, 675, 1200)?.url)
        assertNull(WallpaperRenditions.upgradeAfter(cdn + master, cdn + original, 1080, 1920))
        assertNull(WallpaperRenditions.upgradeAfter(cdn + master, cdn + master.replace("_p2", "_p3"), 675, 1200))
        assertNull(WallpaperRenditions.upgradeAfter(cdn + master, cdn + master, 160, 240))
        assertTrue(WallpaperRenditions.originalCandidates(cdn + original, true).all { it.endsWith(original) })
    }

    @Test fun unhealthyHostIsNotReintroducedByReservingOriginal() {
        repeat(3) { EndpointHealthTracker.record(cdn + original, false, 90) }
        val urls = WallpaperRenditions.manualCandidates(cdn + original, false, 3)
        assertTrue(urls.first().endsWith(master))
        assertTrue(urls.any { it.endsWith(original) })
        assertTrue(urls.none { it.startsWith(cdn) })
        assertFalse(WallpaperRenditions.thumbnail(cdn + original)!!.startsWith(cdn))
    }

    @Test fun wallhavenUsesOriginalAspectThumbnailForUiOnly() {
        val source = "https://w.wallhaven.cc/full/q2/wallhaven-q2wxm7.jpg"
        val preview = "https://th.wallhaven.cc/orig/q2/q2wxm7.jpg"
        assertEquals(preview, WallpaperRenditions.thumbnail(source))
        assertTrue(WallpaperUrlPolicy.isImageRequestAllowed(preview))
        assertFalse(WallpaperUrlPolicy.isAllowed(preview))
        assertEquals(listOf(source), WallpaperRenditions.manualCandidates(source, true, 3))
        assertTrue(WallpaperRenditions.manualCandidates(preview, false, 3).isEmpty())
        for (spoof in listOf(preview.replace("q2/", "xx/"), preview.replace("th.", "other."),
            preview.replace("https:", "http:"), preview.replace(".cc/", ".cc:8080/"), "$preview?sig=1")) {
            assertFalse(WallpaperUrlPolicy.isImageRequestAllowed(spoof))
        }
    }

    @Test fun unknownAndSignedPathsNeverProduceGuessedPreviews() {
        for (input in listOf("$cdn$original?token=x", "https://pixiv.cat/124-3.jpg",
            "http://i.pximg.net$original", "$cdn:8443$original", "https://user@i.pximg.net$original",
            "https://foo.pixiv.re$original", "https://w.wallhaven.cc/full/xx/wallhaven-q2wxm7.jpg")) {
            assertNull(WallpaperRenditions.thumbnail(input))
        }
        assertEquals(listOf("$cdn$original?token=x"), WallpaperRenditions.manualCandidates("$cdn$original?token=x", true, 3))
        assertTrue(WallpaperRenditions.manualCandidates(cdn + original, false, 0).isEmpty())
    }

    @Test fun booruUsesOnlySamePostMetadataAndNeverDownloadsThumbnailAsWallpaper() {
        val root = "https://safebooru.org"
        val original = "$root/images/3936/a.png"
        val preview = "$root/thumbnails/3936/thumbnail_a.jpg"
        val medium = "$root/samples/3936/sample_a.jpg"
        val row = JSONObject().put("rating", "general").put("file_url", original)
            .put("width", 1600).put("height", 2400)
            .put("preview_url", preview).put("sample_url", medium).put("sample_width", 800).put("sample_height", 1200)
        assertEquals(original, BooruPoolClient.pickGelUrl(JSONArray().put(row), 0))
        assertEquals(preview, WallpaperRenditions.thumbnail(original))
        assertEquals(listOf(medium, original), WallpaperRenditions.manualCandidates(original, false, 3))
        val other = "$root/images/3936/b.png"
        val tiny = row.put("file_url", other).put("preview_url", "https://attacker.safebooru.org/preview.jpg")
            .put("sample_width", 160).put("sample_height", 240)
        assertEquals(other, BooruPoolClient.pickGelUrl(JSONArray().put(tiny), 0))
        assertNull(WallpaperRenditions.thumbnail(other))
        assertEquals(listOf(other), WallpaperRenditions.manualCandidates(other, false, 3))
    }
}
