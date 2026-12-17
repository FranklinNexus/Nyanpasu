package com.kuroshimira.nyanpasu.network

import android.net.Uri

/** Build equivalent download candidates without losing the Pixiv work or page number. */
object ImageUrlFallback {
    private const val OFFICIAL = "i.pximg.net"
    private val directMirrors = listOf("i.pixiv.re", "i.pixiv.nl")
    private val cdnHosts = directMirrors + listOf(OFFICIAL, "i.pixiv.net", "i.pixiv.cat", "pixiv.yuki.sh")
    private val lookupHosts = listOf("pixiv.cat", "pixiv.re", "pixiv.nl")
    internal fun isPixivDownloadHost(host: String): Boolean = host in cdnHosts || host in lookupHosts
    private val lookupPath = Regex("""/([1-9]\d{0,12}(?:-[1-9]\d{0,5})?)(?:@master1200)?\.(?:jpg|jpeg|png|webp)""")
    private val cdnPath = Regex(
        """(?:/c/[A-Za-z0-9_,.-]+)?/(img-original|img-master|custom-thumb)/img/""" +
            """(\d{4}/\d{2}/\d{2}/\d{2}/\d{2}/\d{2})/""" +
            """([1-9]\d{0,12})_p(\d{1,5})(_(?:master|square|custom)\d+)?\.(?:jpg|jpeg|png|webp)""",
    )

    /** Only full-size and regular CDN paths carry the timestamp and zero-based page we need. */
    internal fun pixivMasterUrl(url: String): String? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme != "https" || host !in cdnHosts || !host.equals(uri.rawAuthority, true) ||
            uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.rawPath
        val (kind, date, pid, page, variant) = cdnPath.matchEntire(path)?.destructured ?: return null
        if (!(path.startsWith("/img-original/") && kind == "img-original" && variant.isEmpty()) &&
            !(path.startsWith("/img-master/") && kind == "img-master" && variant == "_master1200")) return null
        return "https://$host/img-master/img/$date/${pid}_p${page}_master1200.jpg"
    }

    fun candidates(
        primary: String,
        preferPixivProxyFirst: Boolean = false,
        maxCandidates: Int = Int.MAX_VALUE,
    ): List<String> {
        val source = primary.trim()
        if (maxCandidates <= 0 || !WallpaperUrlPolicy.isAllowed(source)) return emptyList()
        val uri = Uri.parse(source)
        val host = uri.host?.lowercase() ?: return emptyList()
        // Host-bound queries, unusual authorities and unknown paths must remain intact.
        if (uri.encodedAuthority?.lowercase() != host || uri.encodedQuery != null || uri.encodedFragment != null)
            return listOf(source)
        val path = uri.encodedPath ?: return listOf(source)

        if (host in lookupHosts) {
            val idAndPage = lookupPath.matchEntire(path)?.groupValues?.get(1) ?: return listOf(source)
            // The lookup service accepts ID[-oneBasedPage].jpg even for a PNG original.
            // Its old @master1200 spelling can return HTTP 400.
            val requested = if ('@' in path) null else source
            return EndpointHealthTracker.rank(
                listOfNotNull(requested) + (listOf(host) + lookupHosts).distinct().map { "https://$it/$idAndPage.jpg" },
            ).take(maxCandidates)
        }
        if (host !in cdnHosts) return listOf(source)
        val match = cdnPath.matchEntire(path) ?: return listOf(source)
        val (kind, date, pid, page, variant) = match.destructured
        val official = "https://$OFFICIAL$path"
        val mirrors = (listOf(host).filter { it in directMirrors } + directMirrors).distinct()
        val mirrorCopies = mirrors.map { "https://$it$path" }
        val pageNumber = page.toInt()
        val idLookup = "https://pixiv.cat/$pid" + (if (pageNumber == 0) "" else "-${pageNumber + 1}") + ".jpg"
        val original = kind == "img-original" && variant.isEmpty() && path.startsWith("/img-original/")
        val masterPath = "/img-master/img/$date/${pid}_p${page}_master1200.jpg"
        val smaller = "https://$OFFICIAL$masterPath"

        val choices = buildList {
            if (original) {
                // Three slow copies of one original exhaust the worker's 40-second budget.
                add(if (preferPixivProxyFirst) mirrorCopies.first() else official)
                add(smaller)
                add("https://${mirrors.first()}$masterPath")
                add(idLookup)
                add(official)
            } else {
                add(if (preferPixivProxyFirst) mirrorCopies.first() else official)
                add(if (preferPixivProxyFirst) official else mirrorCopies.first())
                add(idLookup)
            }
            addAll(mirrorCopies)
            add(source)
        }
        val ranked = EndpointHealthTracker.rank(choices.distinct())
        val limited = ranked.take(maxCandidates)
        // If the host has not tripped its circuit breaker, keep at least one official
        // route, including the smaller rendition when downloading an original.
        val reserve = if (original) smaller else official
        return if (limited.size >= 2 && reserve in ranked && reserve !in limited)
            limited.dropLast(1) + reserve else limited
    }
}
