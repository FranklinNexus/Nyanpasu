package com.kuroshimira.nyanpasu.search

import com.kuroshimira.nyanpasu.network.WallpaperRenditions
import org.json.JSONObject

/** Use only explicit same-post renditions with known, wallpaper-sized dimensions. */
internal fun rememberBooruRenditions(post: JSONObject, selected: SearchImageQuality.Asset) {
    fun sample(width: Int, height: Int) = minOf(width, height) >= 600 && maxOf(width, height) >= 1_080 &&
        width <= selected.width && height <= selected.height && (width < selected.width || height < selected.height)
    val variants = post.optJSONObject("media_asset")?.optJSONArray("variants")
    val advertised = (0 until (variants?.length() ?: 0)).mapNotNull { variants?.optJSONObject(it) }
    val medium = post.optString("sample_url").takeIf { sample(post.optInt("sample_width"), post.optInt("sample_height")) }
        ?.takeIf { it.isNotBlank() } ?: advertised.filter {
            sample(it.optInt("width"), it.optInt("height")) && it.optString("url").isNotBlank()
        }.minByOrNull { it.optInt("width").toLong() * it.optInt("height") }?.optString("url").orEmpty()
    val original = post.optString("file_url").takeIf {
        val width = post.optInt("width", post.optInt("image_width"))
        val height = post.optInt("height", post.optInt("image_height"))
        width >= selected.width && height >= selected.height && (width > selected.width || height > selected.height)
    }.orEmpty()
    WallpaperRenditions.rememberBooru(selected.url,
        post.optString("preview_url").ifBlank { post.optString("preview_file_url") }, medium, original)
}
