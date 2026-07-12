package com.kuroshimira.nyanpasu.search

import android.util.Log
import com.kuroshimira.nyanpasu.network.AppHttpClient
import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * 将 Pixiv 作品 ID 解析为可直接下载的高清图 URL。
 * API 已给出 regular URL 时直接交给下载器做路由/镜像回退，避免重复探测。
 */
object PixivIllustResolver {

    private const val TAG = "PixivIllustResolver"
    private const val AJAX = "https://www.pixiv.net/ajax/illust/"

    private val MIRROR_TEMPLATES = listOf(
        "https://pixiv.cat/%d.jpg",
        "https://pixiv.cat/%d@master1200.jpg",
    )

    suspend fun bestImageUrl(
        pixivId: Long,
        fallback: String = "",
        preferMirrorFirst: Boolean = false,
    ): String {
        if (fallback.isNotEmpty() && WallpaperUrlPolicy.isAllowed(fallback)) {
            // 下载器自身会做镜像回退；预先 HEAD/Range 探测只会重复网络等待。
            Log.d(TAG, "use lolicon regular url")
            return fallback
        }
        if (pixivId <= 0L) return fallback
        if (preferMirrorFirst) {
            mirrorUrl(pixivId)?.let { return it }
            resolveViaAjax(pixivId)?.let { return it }
        } else {
            resolveViaAjax(pixivId)?.let { resolved ->
                if (WallpaperUrlPolicy.isAllowed(resolved)) {
                    return resolved
                }
            }
            mirrorUrl(pixivId)?.let { return it }
        }
        return fallback
    }

    private suspend fun resolveViaAjax(pixivId: Long): String? {
        return try {
            val text =
                AppHttpClient.getStringResilient(
                    "$AJAX$pixivId",
                    mapOf("Accept" to "application/json"),
                ) ?: return null
            val urls =
                JSONObject(text)
                    .optJSONObject("body")
                    ?.optJSONObject("urls")
                    ?: return null
            listOf("regular", "original")
                .mapNotNull { key -> urls.optString(key, "").takeIf { it.isNotEmpty() } }
                .firstOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ajax illust failed type=${e.javaClass.simpleName}")
            null
        }
    }

    private fun mirrorUrl(pixivId: Long): String? =
        MIRROR_TEMPLATES.shuffled().firstOrNull()?.format(pixivId)
}
