package com.kuroshimira.nyanpasu.network

import android.net.Uri

/** 图源下载失败时的镜像/反代候选（保持 https + 白名单内）。 */
object ImageUrlFallback {

    private val PIXIV_PROXY_HOSTS =
        listOf(
            "i.pixiv.re",
            "i.pixiv.nl",
            "pixiv.yuki.sh",
        )

    fun candidates(
        primary: String,
        preferPixivProxyFirst: Boolean = false,
        maxCandidates: Int = Int.MAX_VALUE,
    ): List<String> {
        if (primary.isBlank()) return emptyList()
        val trimmed = primary.trim()
        val ordered = linkedSetOf<String>()
        val uri = Uri.parse(trimmed)
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.encodedPath?.takeIf { it.isNotEmpty() }
        if (path == null) return filterAllowed(listOf(trimmed)).take(maxCandidates.coerceAtLeast(0))

        val isOfficialPixiv = host.contains("pximg.net") || host.contains("pixiv.net")
        if (isOfficialPixiv) {
            if (!preferPixivProxyFirst) ordered.add(trimmed)
            for (proxy in PIXIV_PROXY_HOSTS) {
                ordered.add("https://$proxy$path")
            }
            if (preferPixivProxyFirst) ordered.add(trimmed)
        } else {
            ordered.add(trimmed)
        }
        if (host.endsWith(".pixiv.re") || host.endsWith(".pixiv.nl")) {
            val barePath = path
            for (proxy in PIXIV_PROXY_HOSTS) {
                if (host != proxy) ordered.add("https://$proxy$barePath")
            }
        }
        val allowed = EndpointHealthTracker.rank(filterAllowed(ordered))
        val limit = maxCandidates.coerceAtLeast(0)
        if (allowed.size <= limit) return allowed
        if (!preferPixivProxyFirst || !isOfficialPixiv || trimmed !in allowed || limit == 0) {
            return allowed.take(limit)
        }
        if (limit == 1) return listOf(trimmed)
        val limited = allowed.take(limit)
        return if (trimmed in limited) limited else limited.dropLast(1) + trimmed
    }

    private fun filterAllowed(urls: Iterable<String>): List<String> =
        urls.filter { WallpaperUrlPolicy.isAllowed(it) }.distinct()
}
