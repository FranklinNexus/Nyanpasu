package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.DanbooruSearchClient
import com.kuroshimira.nyanpasu.network.WallpaperImageIdentity
import com.kuroshimira.nyanpasu.wallpaper.WallpaperPrefs
import java.net.URLDecoder
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DanbooruSearchClientTest {
    private fun post(label: String, style: String, w: Int, h: Int, pid: Int = 0) = JSONObject()
        .put("file_url", "https://cdn.donmai.us/$label.jpg")
        .put("rating", "g").put("file_ext", "jpg").put("pixiv_id", pid)
        .put("tag_string", style).put("image_width", w).put("image_height", h)

    @Test
    fun strictSearchChecksStyleAndUsesFreshWorkBelowExhaustedQualityBand() = runBlocking {
        for (compact in listOf(false, true)) {
            for ((value, tag) in listOf(5 to "small_breasts", 95 to "large_breasts")) {
                val posts = JSONArray()
                    .put(post("irrelevant", "medium_breasts", 1440, 3000, 10))
                    .put(post("unknown-rating", tag, 1440, 3000, 12).put("rating", "unknown"))
                    .put(post("reprint", tag, 1440, 3000, 11))
                    .put(post("old", tag, 1440, 3000, 14))
                    .put(post("new", tag, 800, 1300, 15))
                    .put(post("too-small", tag, 400, 600, 16))
                var calls = 0
                val selected = DanbooruSearchClient.fetchPixiv(
                    emptyList(), emptyArray(), value, 2, true, false, emptyArray(),
                    requirePixivId = !compact, compactTags = compact,
                    fetchPosts = { url ->
                        calls++
                        val terms = URLDecoder.decode(url.substringAfter("&tags=").substringBefore('&'), "UTF-8").split(' ')
                        if (value == 95) {
                            assertEquals(listOf("large_breasts"), terms.filter { ':' !in it })
                        } else assertEquals(2, terms.count { it.startsWith("~") })
                        posts.toString()
                    },
                    acceptCandidate = { it != "https://pixiv.cat/11.jpg" && it != "https://cdn.donmai.us/old.jpg" },
                )
                assertEquals(1, calls)
                assertEquals("https://cdn.donmai.us/new.jpg", selected)
            }
        }
    }

    @Test
    fun failedPixivDownloadHostStillAllowsIndependentCdnButNeverARepeatedPixivWork() = runBlocking {
        val posts = JSONArray()
            .put(post("duplicate", "petite", 1440, 3000, 14))
            .put(post("fresh", "petite", 800, 1300, 15))
        val result = DanbooruSearchClient.fetchPixiv(
            emptyList(), emptyArray(), 0, 0, true, false, emptyArray(),
            requirePixivId = false, compactTags = false, fetchPosts = { posts.toString() },
            acceptCandidate = { it.startsWith("https://cdn.donmai.us/") },
            acceptIdentity = { it != "https://pixiv.cat/14.jpg" },
        )
        assertEquals("https://cdn.donmai.us/fresh.jpg", result)
    }

    @Test
    fun aPreparedDanbooruFileReservesThenReceiptsItsPixivWorkAcrossCacheLoss() = runBlocking {
        val prefs = WallpaperPrefs.prefs(RuntimeEnvironment.getApplication())
        prefs.edit().clear().commit()
        val result = DanbooruSearchClient.fetchPixiv(emptyList(), emptyArray(), 0, 0, false, false,
            emptyArray(), requirePixivId = true, compactTags = true,
            fetchPosts = { JSONArray().put(post("cross-source", "blue_hair", 1440, 3000, 123456)).toString() })
        assertEquals("https://cdn.donmai.us/cross-source.jpg", result)
        WallpaperPrefs.saveBufferSourceUrl(prefs, "a", result, "settings")
        repeat(260) { WallpaperImageIdentity.rememberDanbooruPixiv("https://cdn.donmai.us/different-$it.jpg", 400L + it) }
        assertEquals(null, WallpaperImageIdentity.linkedPixivForKey(WallpaperImageIdentity.dedupeKey(result)))
        val key = "pixiv:123456"
        assertFalse(key in WallpaperPrefs.recentAppliedUrlsForDedup(prefs))
        assertTrue(key in WallpaperPrefs.recentUrlsForDedup(prefs))
        WallpaperPrefs.clearBufferSourceUrl(prefs, "a")
        assertFalse(key in WallpaperPrefs.recentUrlsForDedup(prefs))
        WallpaperPrefs.appendRecentFetchedUrl(prefs, result)
        assertTrue(key in WallpaperPrefs.recentAppliedUrlsForDedup(prefs))
        assertEquals(1, WallpaperPrefs.readRecentFetchedUrlsList(prefs).size)
    }

    @Test
    fun exhaustedFullPagesResumeAtThirdPageAndKeepRatingStyleAndQuery() = runBlocking {
        val requests = mutableListOf<String>()
        val exhausted = JSONArray().apply { repeat(25) { put(post("old", "small_breasts", 1200, 1800)) } }
        suspend fun search() = DanbooruSearchClient.fetchPixiv(
            listOf("blue_hair"), emptyArray(), 5, 0, true, false, emptyArray(),
            requirePixivId = false, compactTags = true,
            fetchPosts = { url ->
                requests += url
                if (url.endsWith("&page=3")) JSONArray()
                    .put(post("wrong-style", "large_breasts", 1440, 3000))
                    .put(post("wrong-rating", "small_breasts", 1440, 3000).put("rating", "e"))
                    .put(post("new", "small_breasts", 800, 1300)).toString()
                else exhausted.toString()
            },
            acceptCandidate = { !it.endsWith("/old.jpg") },
        )

        assertEquals("", search())
        assertEquals(listOf("1", "2"), requests.map { it.substringAfter("&page=") })
        assertEquals("https://cdn.donmai.us/new.jpg", search())
        assertEquals(listOf("1", "2", "3"), requests.map { it.substringAfter("&page=") })
        assertEquals(1, requests.map { it.substringBefore("&page=") }.distinct().size)
        assertTrue(URLDecoder.decode(requests.first(), "UTF-8").contains("tags=rating:general blue_hair"))
    }

    @Test
    fun poolAlternativesKeepRequiredTagsAndSliderTogether() {
        val alternatives = DanbooruSearchClient.poolQueries(listOf("cat|dog", "blue_hair"), emptyList(), "small_breasts|petite")
        assertEquals(4, alternatives.size)
        assertTrue(alternatives.all { tags ->
            val terms = tags.split(' ')
            "blue_hair" in terms && terms.any { it == "dog" || it == "cat" } &&
                terms.any { it == "small_breasts" || it == "petite" }
        })
    }
}
