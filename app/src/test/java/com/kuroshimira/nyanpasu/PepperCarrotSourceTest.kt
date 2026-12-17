package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import com.kuroshimira.nyanpasu.search.PepperCarrotSource
import org.junit.Assert.*
import org.junit.Test

class PepperCarrotSourceTest {
    private fun remaining(fetch: ((String) -> Boolean) -> String): Set<String> {
        val seen = mutableSetOf<String>()
        repeat(100) {
            val url = fetch { it !in seen }
            if (url.isEmpty()) return seen
            assertTrue("Returned a denied artwork: $url", seen.add(url))
        }
        error("Pool did not exhaust")
    }

    @Test fun freshWorksExhaustWithoutReusingHistoryOrPreviewUrls() {
        val originals = remaining(PepperCarrotSource::fetch)
        assertTrue(originals.size >= 20)
        assertEquals("", PepperCarrotSource.fetch { it !in originals })
        for (original in originals) {
            val preview = requireNotNull(PepperCarrotSource.preview(original))
            assertTrue(WallpaperUrlPolicy.isAllowed(original))
            assertEquals(original.replace("/hi-res/", "/low-res/"), preview)
            assertTrue(WallpaperUrlPolicy.isImageRequestAllowed(preview))
            assertFalse(WallpaperUrlPolicy.isAllowed(preview))
            assertNull(PepperCarrotSource.preview(preview))
        }
    }

    @Test fun offlinePoolUsesSameOriginalIdentityAndOmitsOnlineOnlyWorks() {
        val bundled = remaining(PepperCarrotSource::fetchBundled)
        val online = remaining(PepperCarrotSource::fetch)
        assertTrue(bundled.size >= 6)
        assertTrue(online.size > bundled.size)
        assertEquals(online.filter { PepperCarrotSource.bundledAsset(it) != null }.toSet(), bundled)
        assertEquals(bundled.size, bundled.map { PepperCarrotSource.bundledAsset(it) }.toSet().size)
        assertEquals("", PepperCarrotSource.fetchBundled { it !in online })
    }

    @Test fun sameHostFanArtUnknownPathsAndUrlVariantsDoNotGainApproval() {
        val url = PepperCarrotSource.fetch { true }
        for (other in listOf(url.replace("/hi-res/", "/fan-art/"), "$url?other=1", "$url/../misc.jpg")) {
            assertFalse(WallpaperUrlPolicy.isImageRequestAllowed(other))
            assertNull(PepperCarrotSource.bundledAsset(other))
        }
    }
}
