package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.AppHttpClient
import java.io.IOException
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppHttpClientTest {

    @Test
    fun imageRedirects_allowEveryAllowlistedHop() {
        val requests = mutableListOf<Request>()
        val initial = Request.Builder().url("https://i.pximg.net/start.jpg").build()

        val result =
            AppHttpClient.executeAllowedImageRedirects(initial) { request ->
                requests.add(request)
                if (requests.size == 1) {
                    response(request, 302, "https://i.pixiv.re/final.jpg")
                } else {
                    response(request, 200)
                }
            }

        result.use {
            assertEquals(200, it.code)
            assertEquals("i.pixiv.re", it.request.url.host)
        }
        assertEquals(2, requests.size)
    }

    @Test
    fun imageRedirects_rejectDisallowedHopBeforeRequestingIt() {
        val requests = mutableListOf<Request>()
        val initial = Request.Builder().url("https://i.pximg.net/start.jpg").build()

        assertThrows(IOException::class.java) {
            AppHttpClient.executeAllowedImageRedirects(initial) { request ->
                requests.add(request)
                response(request, 302, "https://tracker.example/final.jpg")
            }
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun wallpaperRequestCannotRedirectToPreviewOnlyCdn() {
        val initial = Request.Builder().url("https://w.wallhaven.cc/full/q2/wallhaven-q2wxm7.jpg").build()
        var requests = 0
        assertThrows(IOException::class.java) {
            AppHttpClient.executeAllowedImageRedirects(initial) { request ->
                requests++
                response(request, 302, "https://th.wallhaven.cc/orig/q2/q2wxm7.jpg")
            }
        }
        assertEquals(1, requests)
    }

    @Test
    fun requestLogLabel_neverContainsQueryOrUserTag() {
        val label =
            AppHttpClient.requestHost(
                "https://api.example.test/search?tag=private_user_tag&token=secret",
            )

        assertEquals("api.example.test", label)
        assertFalse(label.contains("private_user_tag"))
        assertFalse(label.contains("secret"))
    }

    private fun response(request: Request, code: Int, location: String? = null): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .body("".toResponseBody())
            .apply {
                if (location != null) header("Location", location)
            }
            .build()
}
