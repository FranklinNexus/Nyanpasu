package com.kuroshimira.nyanpasu.search

/** Provider 内统一使用的资源质量规则；避免各 API 随机挑到 sample、动图或极低清图。 */
internal object SearchImageQuality {

    enum class Variant {
        ORIGINAL,
        JPEG,
        REGULAR,
        SAMPLE,
        UNKNOWN,
    }

    data class Asset(
        val url: String,
        val width: Int = 0,
        val height: Int = 0,
        val extension: String = "",
        val variant: Variant = Variant.UNKNOWN,
        val bytes: Long = 0L,
    )

    fun chooseBest(assets: Iterable<Asset>): Asset? =
        assets.mapNotNull { asset -> score(asset)?.let { asset to it } }
            .maxByOrNull { it.second }
            ?.first

    /** null 表示硬拒绝；未知尺寸保留为低优先级 fallback。 */
    fun score(asset: Asset): Int? {
        if (asset.url.isBlank()) return null
        val ext =
            asset.extension.ifBlank {
                asset.url.substringBefore('?').substringAfterLast('.', "").lowercase()
            }.lowercase()
        if (ext in BLOCKED_EXTENSIONS) return null

        val variantBonus =
            when (asset.variant) {
                Variant.JPEG -> 8
                Variant.ORIGINAL -> 6
                Variant.REGULAR -> 4
                Variant.UNKNOWN -> 2
                Variant.SAMPLE -> 0
            }
        if (asset.width <= 0 || asset.height <= 0) return variantBonus - 12

        val short = minOf(asset.width, asset.height)
        val long = maxOf(asset.width, asset.height)
        if (short < MIN_SHORT_PX || long < MIN_LONG_PX) return null

        val megaPixels = asset.width.toDouble() * asset.height.toDouble() / 1_000_000.0
        // Search clients do not have a display context. Estimate native coverage
        // on a 1080×2400 phone after the downloader's bounded FIT decode.
        val (decodedWidth, decodedHeight) = scaledWithin(asset.width, asset.height, DECODE_MAX_SIDE)
        val nativeCoverage = minOf(decodedWidth / 1080.0, decodedHeight / 2400.0, 1.0)
        val resolutionScore = (nativeCoverage * nativeCoverage * 64).toInt()
        val ratio = asset.width.toDouble() / asset.height
        val cropRetention = minOf(ratio / TARGET_RATIO, TARGET_RATIO / ratio)
        val cropScore = (cropRetention * 12).toInt()
        val hugeFilePenalty = if (asset.bytes > 25L * 1024L * 1024L) 8 else 0
        val hugePixelPenalty =
            when {
                megaPixels > 30.0 -> 20
                megaPixels > 16.0 -> 8
                else -> 0
            }
        return resolutionScore + cropScore + variantBonus - hugeFilePenalty - hugePixelPenalty
    }

    fun scaledWithin(width: Int, height: Int, maxDimension: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val long = maxOf(width, height)
        if (long <= maxDimension) return width to height
        val scale = maxDimension.toDouble() / long.toDouble()
        return (width * scale).toInt().coerceAtLeast(1) to
            (height * scale).toInt().coerceAtLeast(1)
    }

    private const val MIN_SHORT_PX = 600
    private const val MIN_LONG_PX = 1_000
    private const val DECODE_MAX_SIDE = 4096
    private const val TARGET_RATIO = 1080.0 / 2400.0
    private val BLOCKED_EXTENSIONS = setOf("gif", "webm", "mp4", "zip")
}
