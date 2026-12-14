package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperImageIdentityTest {

    @Test
    fun storedBooruOriginalMatchesAnotherHostsSampleOfTheSameFileOnly() {
        val digest = "24a8bcdef0123456789abcdef0123456"
        val stored = "url:https://cdn.donmai.us/original/24/a8/$digest.png"
        val sample = "https://safebooru.org/samples/81/sample_$digest.jpg?4715345"
        assertEquals("booru-md5:$digest", WallpaperImageIdentity.dedupeKey(stored))
        assertFalse(WallpaperImageIdentity.differsFromAny(sample, setOf(stored)))
        assertTrue(WallpaperImageIdentity.isSameImage(sample, "booru-md5:$digest"))
        assertFalse(WallpaperImageIdentity.isSameImage(sample, stored.replace("24a8", "24b8")))
        assertFalse(WallpaperImageIdentity.isSameImage(stored, sample.replace("safebooru.org", "imgur.com")))
    }

    @Test
    fun storedWallhavenWorkRemainsSeenIfItsFileFormatChanges() {
        val old = "url:https://w.wallhaven.cc/full/ab/wallhaven-abc123.jpg"
        val png = "https://w.wallhaven.cc/full/ab/wallhaven-abc123.png"
        assertTrue(WallpaperImageIdentity.isSameImage(old, png))
        assertTrue(WallpaperImageIdentity.isSameImage("wallhaven:abc123", png))
        assertFalse(WallpaperImageIdentity.isSameImage(old, png.replace("abc123", "abc124")))
    }

    @Test
    fun regularRenditionsAndHistoricMirrorKeysShareTheOriginalWorkId() {
        val keys = listOf(
            "url:https://i.pixiv.re/img-master/img/2024/01/01/12345_p1_master1200.jpg",
            "https://i.pximg.net/c/600x600/custom-thumb/img/2024/01/01/12345_p0_custom1200.jpg?size=1",
            "https://pixiv.nl/12345-2@master1200.jpg",
            "url:https://pixiv.re/12345.jpg",
            "https://pixiv.cat/12345.jpg",
        )
        for (url in keys) {
            assertEquals(url, "pixiv:12345", WallpaperImageIdentity.dedupeKey(url))
        }
        assertFalse(WallpaperImageIdentity.differsFromAny(keys.last(), setOf(keys.first())))
        assertFalse(WallpaperImageIdentity.isSameImage("https://i.imgur.com/12345_p0.jpg", keys.first()))
    }

    @Test
    fun samePixivId_differentHosts() {
        val a = "https://pixiv.cat/12345678.jpg"
        val b = "https://i.pximg.net/img-master/img/2024/01/01/12345678_p0.jpg"
        assertTrue(WallpaperImageIdentity.isSameImage(a, b))
    }

    @Test
    fun differentPixivIds() {
        val a = "https://pixiv.cat/111.jpg"
        val b = "https://pixiv.cat/222.jpg"
        assertFalse(WallpaperImageIdentity.isSameImage(a, b))
    }

    @Test
    fun differsFromAny_usesIdentity() {
        val recent = setOf("https://pixiv.cat/99.jpg")
        assertFalse(
            WallpaperImageIdentity.differsFromAny(
                "https://i.pximg.net/img/2024/99_p0.jpg",
                recent,
            ),
        )
    }

    @Test
    fun canonicalPixivKeysStillMatchMirroredImageUrls() {
        assertTrue(
            WallpaperImageIdentity.isSameImage(
                "pixiv:12345678",
                "https://i.pximg.net/img-original/2024/01/01/12345678_p0.jpg",
            ),
        )
    }
}
