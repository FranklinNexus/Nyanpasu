package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.WallhavenSearchClient
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WallhavenSearchClientTest {
    private fun path(id: String, ext: String = "jpg") =
        "https://w.wallhaven.cc/full/${id.take(2)}/wallhaven-$id.$ext"

    private fun post(id: String = "abc123", ext: String = "jpg") = JSONObject()
        .put("id", id).put("category", "anime").put("purity", "sfw")
        .put("file_type", if (ext == "png") "image/png" else "image/jpeg")
        .put("dimension_x", 1080).put("dimension_y", 1920).put("file_size", 3_000_000)
        .put("tags", JSONArray().put(JSONObject().put("name", "anime girls")))
        .put("path", path(id, ext))
        .put("thumbs", JSONObject().put("large", "https://th.wallhaven.cc/lg/ab/abc123.jpg"))

    private fun page(vararg entries: JSONObject) =
        JSONObject().put("data", JSONArray().apply { entries.forEach { put(it) } }).toString()

    @Test
    fun anonymousSearchValidatesMetadataAndOriginalBeforeConsultingHistory() = runBlocking {
        val payload = page(
            post().put("purity", "sketchy"), post().put("purity", "nsfw"),
            post().put("purity", JSONObject.NULL), post().put("category", "people"),
            post().put("dimension_x", 1079), post().put("dimension_y", 1919),
            post().put("dimension_y", JSONObject.NULL), post().put("dimension_x", 3840),
            post().put("file_type", "image/webp"), post().put("file_type", "image/png"),
            post().put("path", "https://th.wallhaven.cc/lg/ab/abc123.jpg"),
            post().put("path", "https://w.wallhaven.cc.evil.test/full/ab/wallhaven-abc123.jpg"),
            post().put("path", path("def123")), post().put("path", JSONObject.NULL),
            post("old111"), post("new222", "png"),
        )
        val visited = mutableListOf<String>()
        var calls = 0
        val pool = WallhavenSearchClient.Pool({ url ->
            calls++
            val endpoint = URI(url)
            assertEquals("https", endpoint.scheme)
            assertEquals("wallhaven.cc", endpoint.host)
            assertEquals("/api/v1/search", endpoint.path)
            assertEquals(setOf("categories=010", "purity=100", "atleast=1080x1920", "ratios=portrait", "sorting=random"),
                endpoint.query.split('&').toSet())
            payload
        })
        assertEquals(path("new222", "png"), pool.fetch { url ->
            visited += url
            url != path("old111")
        })
        assertEquals(listOf(path("old111"), path("new222", "png")), visited)
        assertEquals(1, calls)
    }

    @Test
    fun concurrentRefreshesShareAListingAndNeverConsumeTheSameRowTwice() = runBlocking {
        var calls = 0
        val pool = WallhavenSearchClient.Pool({ _ ->
            calls++
            yield()
            page(post("first1"), post("first1"), post("other2"))
        }, { 100L })
        val urls = listOf(async { pool.fetch { true } }, async { pool.fetch { true } }).awaitAll()
        assertEquals(setOf(path("first1"), path("other2")), urls.toSet())
        assertEquals("", pool.fetch { true })
        assertEquals(1, calls)
    }

    @Test fun untaggedListingNeedsTheSameArtworksCheckedDetail() = runBlocking {
        val listing = page(*listOf("reject", "miskey", "accept").map { post(it).apply { remove("tags") } }.toTypedArray())
        val requests = mutableListOf<String>()
        val pool = WallhavenSearchClient.Pool({ url ->
            requests += url
            when {
                "/search" in url -> listing
                url.endsWith("/reject") -> JSONObject().put("data", post("reject")
                    .put("tags", JSONArray().put(JSONObject().put("name", "AI Art")))).toString()
                url.endsWith("/miskey") -> JSONObject().put("data", post("other2")).toString()
                else -> JSONObject().put("data", post("accept")).toString()
            }
        })
        repeat(2) { assertEquals("", pool.fetch { true }) }
        assertEquals(path("accept"), pool.fetch { true })
        assertEquals(1, requests.count { "/search" in it })
        assertEquals(3, requests.count { "/v1/w/" in it })
    }

    @Test
    fun failuresNeverProduceImageUrlsAndOldCachedMetadataExpires() = runBlocking {
        var now = 0L
        var calls = 0
        val pool = WallhavenSearchClient.Pool({ _ ->
            when (++calls) {
                1 -> "<html>unavailable</html>"
                2 -> page(post("first1"), post("stale2"))
                else -> null
            }
        }, { now })
        assertEquals("", pool.fetch { true })
        assertEquals("", pool.fetch { true })
        assertEquals(1, calls)
        now += 2_000L
        assertEquals(path("first1"), pool.fetch { true })
        now += 300_000L
        assertEquals("", pool.fetch { true })
        assertEquals(3, calls)
    }

    @Test
    fun propagatesCancellationFromSharedHttpCall() = runBlocking {
        val pool = WallhavenSearchClient.Pool({ _ -> throw CancellationException("cancelled") })
        var returned = false
        try {
            pool.fetch { true }
            returned = true
        } catch (e: CancellationException) {
            assertTrue(e.message.orEmpty().contains("cancelled"))
        }
        assertFalse(returned)
    }
}
