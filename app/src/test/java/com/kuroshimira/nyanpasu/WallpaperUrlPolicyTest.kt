package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperUrlPolicyTest {

    @Test
    fun isHostAllowed_pixivRe() {
        assertTrue(WallpaperUrlPolicy.isHostAllowed("i.pixiv.re"))
    }

    @Test
    fun isHostAllowed_subdomain() {
        assertTrue(WallpaperUrlPolicy.isHostAllowed("i.pximg.net"))
    }

    @Test
    fun isHostAllowed_rejectsUnknown() {
        assertFalse(WallpaperUrlPolicy.isHostAllowed("evil.example.com"))
    }

    @Test
    fun wallhavenOriginalHostOnly() {
        assertTrue(WallpaperUrlPolicy.isHostAllowed("w.wallhaven.cc"))
        assertFalse(WallpaperUrlPolicy.isHostAllowed("w.wallhaven.cc.example.org"))
        assertFalse(WallpaperUrlPolicy.isHostAllowed("other.wallhaven.cc"))
        assertFalse(WallpaperUrlPolicy.isHostAllowed("th.wallhaven.cc"))
    }

    @Test
    fun isHostAllowed_pixivNl() {
        assertTrue(WallpaperUrlPolicy.isHostAllowed("i.pixiv.nl"))
    }

    @Test
    fun isAllowed_requiresHttps() {
        assertFalse(WallpaperUrlPolicy.isAllowed("http://i.pixiv.re/img.jpg"))
    }

    @Test
    fun isHostAllowed_acceptsConfiguredXbooruDomain() {
        assertTrue(WallpaperUrlPolicy.isHostAllowed("img.xbooru.com"))
        assertFalse(WallpaperUrlPolicy.isHostAllowed("img.xbooru.org"))
        assertFalse(WallpaperUrlPolicy.isHostAllowed("api.yetal.ml"))
    }
}
