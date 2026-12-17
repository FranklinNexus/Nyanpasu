package com.kuroshimira.nyanpasu.network

import java.net.URI

/**
 * 跨 CDN / 镜像 URL 识别是否为同一张图（主要按 Pixiv pid）。
 * 粉+蓝独立锁屏、去重 recent 时不能只做字符串比较。
 */
object WallpaperImageIdentity {

    private val lookupHosts = setOf("pixiv.cat", "pixiv.re", "pixiv.nl", "loli.gg")
    private val cdnHosts = setOf("i.pximg.net", "i.pixiv.net", "i.pixiv.re", "i.pixiv.nl", "i.pixiv.cat", "pixiv.yuki.sh")
    private val lookupPath = Regex("""(?i)^/([0-9]+)(?:-[0-9]+)?(?:@master[0-9]+)?(?:\.(?:jpe?g|png|webp|gif))?$""")
    private val cdnFilename = Regex("""(?i)^([0-9]+)_p[0-9]+(?:_(?:master|square|custom)[0-9]+)?(?:\.(?:jpe?g|png|webp|gif))?$""")
    private val canonicalId = Regex("""(?:pixiv:[0-9]+|booru-md5:[a-f0-9]{32}|wallhaven:[a-z0-9]{6})""")
    private val booruFile = Regex("""(?i)(?:sample[_-]|preview[_-])?([a-f0-9]{32})\.(?:jpe?g|png|webp|gif)""")
    private val booruHosts = setOf("cdn.donmai.us", "danbooru.donmai.us", "safebooru.org", "tbib.org",
        "xbooru.com", "img.xbooru.com", "img3.gelbooru.com", "img4.gelbooru.com")
    private val wallhavenFile = Regex("""/full/([a-z0-9]{2})/wallhaven-([a-z0-9]{6})\.(?:jpg|png)""")
    // Danbooru may serve a Pixiv work from its own CDN. Only a selected provider post
    // can assert this link; a numeric filename on a third-party host cannot.
    private val linkedPixiv = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }

    @Synchronized
    internal fun rememberDanbooruPixiv(fileUrl: String, pixivId: Long) {
        val uri = runCatching { URI(fileUrl) }.getOrNull() ?: return
        if (pixivId > 0 && uri.scheme == "https" && uri.host?.lowercase() in setOf("cdn.donmai.us", "danbooru.donmai.us"))
            linkedPixiv[dedupeKey(fileUrl)] = "pixiv:$pixivId"
    }

    @Synchronized
    internal fun linkedPixivForKey(key: String): String? = linkedPixiv[key]

    fun dedupeKey(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed
        if (!trimmed.contains('/') && canonicalId.matches(trimmed.lowercase())) return trimmed.lowercase()
        // 1.2.9 sometimes stored regular renditions and lookup mirrors as url: keys.
        // Normalize those records on read, without clearing the user's history.
        val raw = if (trimmed.startsWith("url:", ignoreCase = true)) trimmed.substring(4) else trimmed
        val pathUrl = raw.substringBefore('?').substringBefore('#')
        val uri = try { URI(pathUrl) } catch (_: java.net.URISyntaxException) { null }
        val host = uri?.host?.lowercase()
        val path = uri?.rawPath.orEmpty()
        // These providers name files by the original content digest, including the sample_
        // spelling. Only recognize this convention on known hosts; a similar filename alone
        // on an arbitrary image host isn't evidence that two works are identical.
        if (host in booruHosts) {
            booruFile.matchEntire(path.substringAfterLast('/'))?.let { return "booru-md5:${it.groupValues[1].lowercase()}" }
        }
        if (host == "w.wallhaven.cc") {
            wallhavenFile.matchEntire(path)?.destructured?.let { (prefix, id) ->
                if (id.startsWith(prefix)) return "wallhaven:$id"
            }
        }
        val match = when (host) {
            in lookupHosts -> lookupPath.matchEntire(path)
            in cdnHosts -> cdnFilename.matchEntire(path.substringAfterLast('/'))
            else -> null
        }
        return match?.let { "pixiv:${it.groupValues[1]}" } ?: "url:${pathUrl.lowercase()}"
    }

    fun isSameImage(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        val left = dedupeKey(a)
        val right = dedupeKey(b)
        return left == right || (linkedPixivForKey(left) ?: left) == (linkedPixivForKey(right) ?: right)
    }

    fun differsFromAny(url: String, others: Collection<String>): Boolean {
        if (url.isBlank()) return true
        val key = dedupeKey(url)
        val alias = linkedPixivForKey(key) ?: key
        if (others is Set && (key in others || alias in others)) return false
        return others.none {
            val other = dedupeKey(it)
            other == key || other == alias || linkedPixivForKey(other) == alias
        }
    }
}
