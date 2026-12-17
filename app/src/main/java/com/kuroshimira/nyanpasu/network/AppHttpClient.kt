package com.kuroshimira.nyanpasu.network

import android.util.Log
import java.io.IOException
import java.net.ProtocolException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 全应用共享 OkHttp：JSON API 与图片下载共用 UA / Pixiv Referer 规则。
 * 搜索 API 带重试；弱网环境下由 [NetworkEnvironment] 调整镜像顺序。
 */
object AppHttpClient {

    private const val TAG = "AppHttpClient"

    const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36 Nyanpasu/1.0"

    private val uaInterceptor =
        Interceptor { chain ->
            var req = chain.request()
            if (req.header("User-Agent") == null) {
                req = req.newBuilder().header("User-Agent", BROWSER_UA).build()
            }
            chain.proceed(req)
        }

    private val pixivRefererInterceptor =
        Interceptor { chain ->
            var req = chain.request()
            val host = req.url.host.lowercase()
            val needReferer =
                host.contains("pixiv") ||
                    host.contains("pximg") ||
                    host.endsWith(".pixiv.re") ||
                    host == "pixiv.re" ||
                    host.endsWith(".teimg.com")
            if (needReferer && req.header("Referer") == null) {
                req = req.newBuilder().header("Referer", "https://www.pixiv.net/").build()
            }
            chain.proceed(req)
        }

    private val allowedImageRedirectInterceptor =
        Interceptor { chain ->
            executeAllowedImageRedirects(chain.request()) { request -> chain.proceed(request) }
        }

    /** 搜索 / Booru / Ajax：适度超时 + 失败重试。 */
    val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .addInterceptor(uaInterceptor)
            .addInterceptor(pixivRefererInterceptor)
            .build()
    }

    /** Coil 拉图：弱网/VPN 下需要更长的读超时。 */
    val imageClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(55, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(allowedImageRedirectInterceptor)
            .addInterceptor(uaInterceptor)
            .addInterceptor(pixivRefererInterceptor)
            .build()
    }

    suspend fun getString(url: String, headers: Map<String, String> = emptyMap()): String? {
        return try {
            val budget = coroutineContext[ApiCallBudget]
            if (budget == null) executeString(apiClient.newCall(buildGet(url, headers)))
            else budget.request(requestHost(url)) { executeString(apiClient.newCall(buildGet(url, headers))) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GET failed host=${requestHost(url)} type=${e.javaClass.simpleName}")
            null
        }
    }

    /** 同一 URL 最多 3 次短退避，应对瞬时断连 / DNS 抖动。 */
    suspend fun getStringResilient(
        url: String,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = 3,
    ): String? {
        val backoffMs = longArrayOf(0L, 350L, 900L)
        repeat(attempts.coerceAtMost(backoffMs.size)) { attempt ->
            if (attempt > 0) delay(backoffMs[attempt])
            getString(url, headers)?.let { return it }
        }
        return null
    }

    fun getStringBlocking(url: String, headers: Map<String, String> = emptyMap()): String? =
        try {
            val request = buildGet(url, headers)
            apiClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                response.body?.string()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GET failed host=${requestHost(url)} type=${e.javaClass.simpleName}")
            null
        }

    /** OkHttp callback + cancellation bridge，确保协程超时时会真正终止底层 HTTP 请求。 */
    private suspend fun executeString(call: Call): String? =
        suspendCancellableCoroutine { continuation ->
            val startedAt = System.nanoTime()
            continuation.invokeOnCancellation { cause ->
                if (cause is TimeoutCancellationException) {
                    EndpointHealthTracker.recordListing(
                        call.request().url.toString(),
                        success = false,
                        elapsedMs = elapsedMillis(startedAt),
                    )
                }
                call.cancel()
            }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!call.isCanceled()) {
                            Log.w(
                                TAG,
                                "GET failed host=${call.request().url.host} type=${e.javaClass.simpleName}",
                            )
                        }
                        if (!call.isCanceled()) {
                            EndpointHealthTracker.recordListing(
                                call.request().url.toString(),
                                success = false,
                                elapsedMs = elapsedMillis(startedAt),
                            )
                        }
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.success(null))
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val successful = response.isSuccessful
                        val value =
                            try {
                                response.use {
                                    if (it.isSuccessful) it.body?.string() else null
                                }
                            } catch (e: CancellationException) {
                                if (continuation.isActive) continuation.cancel(e)
                                return
                            } catch (e: Exception) {
                                Log.w(
                                    TAG,
                                    "GET body failed host=${call.request().url.host} type=${e.javaClass.simpleName}",
                                )
                                null
                            }
                        EndpointHealthTracker.recordListing(
                            call.request().url.toString(),
                            success = successful && value != null,
                            elapsedMs = elapsedMillis(startedAt),
                        )
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.success(value))
                        }
                    }
                },
            )
        }

    private fun elapsedMillis(startedAtNanos: Long): Long =
        ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(0L)

    suspend fun probeUrl(url: String): Boolean =
        withContext(Dispatchers.IO) {
            if (httpProbe(url, "HEAD")) return@withContext true
            httpProbe(url, "GET", rangeBytes = true)
        }

    fun probeUrlBlocking(url: String): Boolean {
        if (httpProbe(url, "HEAD")) return true
        return httpProbe(url, "GET", rangeBytes = true)
    }

    private fun httpProbe(url: String, method: String, rangeBytes: Boolean = false): Boolean =
        try {
            val builder = Request.Builder().url(url)
            val request =
                if (method == "HEAD") {
                    builder.head().build()
                } else {
                    if (rangeBytes) builder.header("Range", "bytes=0-0")
                    builder.get().build()
                }
            apiClient.newCall(request).execute().use { response ->
                response.code in 200..399
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "probe $method host=${requestHost(url)} type=${e.javaClass.simpleName}")
            false
        }

    internal fun executeAllowedImageRedirects(
        initialRequest: Request,
        proceed: (Request) -> Response,
    ): Response {
        var request = initialRequest
        val wallhavenPreview = WallpaperRenditions.isWallhavenThumbnail(initialRequest.url.toString())
        repeat(MAX_IMAGE_REDIRECTS + 1) { redirectCount ->
            requireAllowedImageUrl(request)
            val response = proceed(request)
            val location = response.header("Location")
            if (response.code !in IMAGE_REDIRECT_CODES || location.isNullOrBlank()) return response
            if ((response.code == 307 || response.code == 308) &&
                request.method != "GET" && request.method != "HEAD"
            ) {
                return response
            }
            if (redirectCount >= MAX_IMAGE_REDIRECTS) {
                response.close()
                throw ProtocolException("Too many wallpaper redirects")
            }
            val target = response.request.url.resolve(location) ?: return response
            // Never accept a preview-only CDN redirect as a successful wallpaper download.
            val allowed = if (wallhavenPreview) WallpaperUrlPolicy.isImageRequestAllowed(target.toString())
                else WallpaperUrlPolicy.isAllowed(target.toString())
            if (!allowed) {
                response.close()
                throw IOException("Blocked wallpaper redirect host=${target.host}")
            }
            val previous = response.request.url
            val next = response.request.newBuilder().url(target)
            if (previous.host != target.host || previous.port != target.port) {
                next.removeHeader("Authorization")
            }
            response.close()
            request = next.build()
        }
        throw ProtocolException("Too many wallpaper redirects")
    }

    private fun requireAllowedImageUrl(request: Request) {
        if (!WallpaperUrlPolicy.isImageRequestAllowed(request.url.toString())) {
            throw IOException("Blocked wallpaper request host=${request.url.host}")
        }
    }

    internal fun requestHost(url: String): String =
        runCatching { URI(url).host?.lowercase() }
            .getOrNull()
            .orEmpty()
            .ifEmpty { "invalid" }

    private fun buildGet(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (key, value) -> builder.header(key, value) }
        return builder.build()
    }

    private val IMAGE_REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
    private const val MAX_IMAGE_REDIRECTS = 10
}
