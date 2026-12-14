package com.kuroshimira.nyanpasu.network

import com.kuroshimira.nyanpasu.search.PepperCarrotSource
import java.net.URI

/** An artwork's preview and transfer sources; previews never enter the wallpaper candidate list. */
object WallpaperRenditions {
    data class Upgrade(val url: String, val sampleWidth: Int, val sampleHeight: Int)

    internal fun isWallpaperSize(width: Int, height: Int) = minOf(width, height) >= 600 && maxOf(width, height) >= 1_000

    /** Only advertise HD when we actually decoded a smaller rendition of the exact same post/page. */
    internal fun upgradeAfter(source: String, used: String, width: Int, height: Int): Upgrade? {
        if (!isWallpaperSize(width, height)) return null
        val related = synchronized(known) { known[source] }
        if (related != null && used == related.medium) return Upgrade(related.full ?: source, width, height)
        if (used == source && related?.full != null) return Upgrade(related.full, width, height)
        val master = ImageUrlFallback.pixivMasterUrl(source) ?: return null
        val full = related?.full ?: source
        val regularPath = URI(master).rawPath
        if (URI(full).rawPath == regularPath || ImageUrlFallback.pixivMasterUrl(used) == null ||
            URI(used).rawPath != regularPath) return null
        return Upgrade(full, width, height)
    }

    internal fun originalCandidates(url: String, preferProxy: Boolean): List<String> {
        val path = runCatching { URI(url).rawPath }.getOrNull() ?: return emptyList()
        // No thumbnails, other pages, lower-resolution fallbacks or guessed filename extensions.
        return ImageUrlFallback.candidates(url, preferProxy).filter { URI(it).rawPath == path }
    }
    private val wallhaven = Regex("""https://w\.wallhaven\.cc/full/([a-z0-9]{2})/wallhaven-([a-z0-9]{6})\.(?:jpg|png)""")
    private val wallThumb = Regex("""https://th\.wallhaven\.cc/orig/([a-z0-9]{2})/([a-z0-9]{6})\.jpg""")

    private data class Related(val preview: String? = null, val medium: String? = null, val full: String? = null)
    // Booru filenames are provider-specific. Keep only exact URLs paired by a single API post.
    private val known = object : LinkedHashMap<String, Related>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Related>?) = size > 256
    }
    private val booruHostGroups = listOf(
        setOf("cdn.donmai.us", "danbooru.donmai.us"),
        setOf("safebooru.org"),
        setOf("tbib.org"),
        setOf("xbooru.com", "img.xbooru.com"),
        setOf("files.yande.re", "assets.yande.re", "yande.re"),
        setOf("konachan.net", "konachan.com"),
    )

    fun thumbnail(original: String): String? {
        val source = original.trim()
        PepperCarrotSource.preview(source)?.let { return it }
        synchronized(known) { known[source]?.preview }?.let { return it }
        wallhaven.matchEntire(source)?.destructured?.let { (prefix, id) ->
            return if (id.startsWith(prefix)) "https://th.wallhaven.cc/orig/$prefix/$id.jpg" else null
        }
        val master = ImageUrlFallback.pixivMasterUrl(source) ?: return null
        val uri = URI(master)
        val small = "/c/540x540_70" + uri.rawPath
        return EndpointHealthTracker.rank(
            listOf(uri.host, "i.pximg.net", "i.pixiv.re", "i.pixiv.nl").distinct().map { "https://$it$small" },
        ).firstOrNull()
    }

    internal fun isWallhavenThumbnail(url: String): Boolean =
        wallThumb.matchEntire(url)?.destructured?.let { (prefix, id) -> id.startsWith(prefix) } == true

    /** Called only with URLs in one provider post whose rating and image quality have passed. */
    internal fun rememberBooru(original: String, preview: String, medium: String = "", full: String = "") {
        val host = imageHost(original) ?: return
        val group = booruHostGroups.firstOrNull { host in it } ?: return
        fun related(url: String) = url.takeIf { it != original && imageHost(it) in group }
        val item = Related(related(preview), related(medium)?.takeIf { it != preview },
            related(full)?.takeIf { it != preview && it != medium })
        if (item.preview != null || item.medium != null || item.full != null) synchronized(known) { known[original] = item }
    }

    private fun imageHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme != "https" || !host.equals(uri.rawAuthority, true) || uri.rawFragment != null ||
            uri.rawPath.substringAfterLast('.').lowercase() !in setOf("jpg", "jpeg", "png", "webp")) return null
        return host
    }

    /** A regular URL doesn't disclose whether the original was a PNG or JPEG. Keep the API's exact pair. */
    internal fun rememberPixivOriginal(regular: String, original: String) {
        val master = ImageUrlFallback.pixivMasterUrl(regular) ?: return
        val originalMaster = ImageUrlFallback.pixivMasterUrl(original) ?: return
        if (regular == master && original != originalMaster && URI(master).rawPath == URI(originalMaster).rawPath)
            synchronized(known) { known[regular] = Related(full = original) }
    }

    fun manualCandidates(original: String, preferProxy: Boolean, max: Int): List<String> {
        if (max <= 0) return emptyList()
        val source = original.trim()
        val primary = ImageUrlFallback.candidates(source, preferProxy)
        if (primary.isEmpty()) return emptyList()
        val related = synchronized(known) { known[source] }
        related?.medium?.let { medium ->
            val healthy = EndpointHealthTracker.rank(listOf(medium) + primary)
            return (listOf(medium).filter { it in healthy } + healthy).distinct().take(max)
        }
        val master = ImageUrlFallback.pixivMasterUrl(source) ?: return primary.take(max)
        val path = URI(master).rawPath
        val mediumCopies = ImageUrlFallback.candidates(master, preferProxy).filter { URI(it).rawPath == path }
        val fullSource = related?.full ?: source
        val fullPath = URI(fullSource).rawPath
        val fullCopies = if (fullPath == path) emptyList() else
            ImageUrlFallback.candidates(fullSource, preferProxy).filter { URI(it).rawPath == fullPath }
        // Rank all tiers together once: an open host must not be reintroduced by a per-tier half-open probe.
        val ranked = EndpointHealthTracker.rank(mediumCopies + fullCopies + primary)
        val medium = ranked.filter { it in mediumCopies }
        val full = ranked.firstOrNull { it in fullCopies } ?: ranked.firstOrNull { it !in mediumCopies }
        // Keep the first two attempts light, reserving a full-size/independent lookup within the cap.
        val lightSlots = if (full != null && max > 1) minOf(max - 1, 2) else max
        return (medium.take(lightSlots) + listOfNotNull(full) + ranked).distinct().take(max)
    }
}
