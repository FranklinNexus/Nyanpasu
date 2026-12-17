package com.kuroshimira.nyanpasu.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.DataInputStream
import java.io.InputStream
import org.json.JSONObject

/** Official HTTPS URLs remain the artwork identity for search, receipts, and history. */
internal object BundledArtwork {
    private const val DIR = "portrait_reserve"
    private const val ORIGIN = "https://www.peppercarrot.com/"
    private var index: Index? = null

    fun assetPath(context: Context, url: String): String? =
        if (url.startsWith(ORIGIN)) index(context).assetPath(url) else null

    fun source(context: Context, url: String): Any =
        assetPath(context, url)?.let { Uri.parse("file:///android_asset/$it") } ?: url

    @Synchronized private fun index(context: Context): Index {
        val assets = context.applicationContext.assets
        return index ?: Index(
            readManifest = { assets.open("$DIR/manifest.json").bufferedReader(Charsets.UTF_8).use { it.readText() } },
            isUsable = { path -> assets.open(path).use(::isWebp) },
        ).also { index = it }
    }

    internal class Index(readManifest: () -> String, private val isUsable: (String) -> Boolean) {
        private val entries by lazy {
            try {
                val json = JSONObject(readManifest())
                val names = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]*\\.webp")
                buildMap {
                    for (url in json.keys()) {
                        val name = json.opt(url) as? String ?: continue
                        if (url.startsWith(ORIGIN) && names.matches(name)) put(url, "$DIR/$name")
                    }
                }
            } catch (_: Exception) {
                emptyMap()
            }
        }
        private val usable = mutableMapOf<String, Boolean>()

        @Synchronized fun assetPath(url: String): String? {
            val path = entries[url] ?: return null
            // APK assets are immutable for this process. Only check the first time a file is used.
            return path.takeIf {
                usable.getOrPut(path) { try { isUsable(path) } catch (_: Exception) { false } }
            }
        }
    }

    /** AssetInputStream.available() is the remaining asset length. Also catch invalid WebP payloads. */
    internal fun isWebp(asset: InputStream): Boolean {
        val size = asset.available()
        if (size < 20) return false
        val input = DataInputStream(asset.buffered())
        input.mark(12)
        if (input.readInt() != 0x52494646 || Integer.reverseBytes(input.readInt()) != size - 8 ||
            input.readInt() != 0x57454250) return false // RIFF <little-endian length> WEBP
        input.reset()
        val options = BitmapFactory.Options().apply {
            inSampleSize = 64
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = BitmapFactory.decodeStream(input, null, options) ?: return false
        bitmap.recycle()
        return options.outMimeType == "image/webp"
    }
}
