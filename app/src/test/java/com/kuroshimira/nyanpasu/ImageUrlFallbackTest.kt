package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.EndpointHealthTracker
import com.kuroshimira.nyanpasu.network.ImageUrlFallback
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImageUrlFallbackTest {
    private val date = "2024/01/01/12/34/56"
    private val regular = "/img-master/img/$date/12345_p0_master1200.jpg"
    private val original = "/img-original/img/$date/12345_p7.png"
    private val master = "/img-master/img/$date/12345_p7_master1200.jpg"

    @Before fun resetHealth() = EndpointHealthTracker.resetForTests()

    @Test fun normalRoutePrefersOfficialAndKeepsAnIndependentPageLookup() {
        for (host in listOf("i.pixiv.re", "i.pixiv.nl", "pixiv.yuki.sh", "i.pximg.net")) {
            val urls = ImageUrlFallback.candidates("https://$host$regular", maxCandidates = 3)
            assertEquals("https://i.pximg.net$regular", urls.first())
            assertEquals(3, urls.distinct().size)
            assertTrue("https://pixiv.cat/12345.jpg" in urls)
            assertTrue(urls.all(WallpaperUrlPolicy::isAllowed))
        }
    }

    @Test fun restrictedRoutePrefersMirrorButRetainsOfficialWithinBudget() {
        val urls = ImageUrlFallback.candidates("https://i.pximg.net$regular", true, 3)
        assertEquals("https://i.pixiv.re$regular", urls.first())
        assertTrue("https://i.pximg.net$regular" in urls)
    }

    @Test fun largeOriginalFallsBackToSmallerSamePageAcrossIndependentHosts() {
        for (restricted in listOf(false, true)) {
            val urls = ImageUrlFallback.candidates("https://i.pixiv.nl$original", restricted, 3)
            val firstHost = if (restricted) "i.pixiv.nl" else "i.pximg.net"
            assertEquals(
                listOf("https://$firstHost$original", "https://i.pximg.net$master", "https://i.pixiv.nl$master"),
                urls,
            )
        }
    }

    @Test fun healthRankingStillReservesSmallerRouteWhenOriginalMirrorIsFast() {
        EndpointHealthTracker.record("https://i.pixiv.re$original", true, 10)
        EndpointHealthTracker.record("https://pixiv.cat/12345-8.jpg", true, 11)
        val urls = ImageUrlFallback.candidates("https://i.pixiv.re$original", maxCandidates = 3)
        assertTrue("https://i.pximg.net$master" in urls)
    }

    @Test fun cachedCropAndCustomThumbnailKeepTheirExactVariantAndPage() {
        for (path in listOf(
            "/c/250x250_80_a2/img-master/img/$date/12345_p7_square1200.jpg",
            "/c/540x540_70/custom-thumb/img/$date/12345_p7_custom1200.jpg",
        )) {
            val urls = ImageUrlFallback.candidates("https://i.pixiv.re$path", maxCandidates = 3)
            assertEquals("https://i.pximg.net$path", urls.first())
            assertTrue("https://pixiv.cat/12345-8.jpg" in urls)
        }
    }

    @Test fun idOnlyLookupRepairsOldRenditionSyntaxWithoutGuessingCdnPaths() {
        val urls = ImageUrlFallback.candidates("https://pixiv.cat/12345-2@master1200.jpg", maxCandidates = 3)
        assertEquals(
            listOf("https://pixiv.cat/12345-2.jpg", "https://pixiv.re/12345-2.jpg", "https://pixiv.nl/12345-2.jpg"),
            urls,
        )
    }

    @Test fun opaqueOrSignedPathsAreNeverRewrittenAndLimitsAreHonored() {
        for (url in listOf("https://i.pixiv.re/icon.png", "https://i.pixiv.re$original?token=hidden",
            "https://pixiv.cat/12345.jpg?key=hidden", "https://i.pixiv.re/img-original/img/$date/other.jpg")) {
            assertEquals(listOf(url), ImageUrlFallback.candidates(url))
        }
        assertTrue(ImageUrlFallback.candidates("http://i.pixiv.re$regular").isEmpty())
        assertTrue(ImageUrlFallback.candidates("https://invalid.example$regular").isEmpty())
        assertTrue(ImageUrlFallback.candidates("https://i.pixiv.re$regular", maxCandidates = 0).isEmpty())
        assertEquals(listOf("https://i.pximg.net$regular"),
            ImageUrlFallback.candidates("https://i.pixiv.re$regular", maxCandidates = 1))
    }
}
