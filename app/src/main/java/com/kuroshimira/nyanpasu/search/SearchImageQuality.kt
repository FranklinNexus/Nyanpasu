package com.kuroshimira.nyanpasu.search

import kotlin.math.abs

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
        val resolutionScore =
            if (megaPixels <= IDEAL_MEGAPIXELS) {
                (megaPixels / IDEAL_MEGAPIXELS * 40.0).toInt()
            } else {
                (40.0 - ((megaPixels - IDEAL_MEGAPIXELS) * 0.7).coerceAtMost(15.0)).toInt()
            }
        val ratio = asset.width.toDouble() / asset.height.toDouble()
        val cropRetention = minOf(ratio / TARGET_RATIO, TARGET_RATIO / ratio).coerceIn(0.0, 1.0)
        val cropScore = (cropRetention * 24.0).toInt()
        val portraitBonus = if (asset.height >= asset.width) 6 else 0
        val hugeFilePenalty = if (asset.bytes > 25L * 1024L * 1024L) 8 else 0
        val hugePixelPenalty =
            when {
                megaPixels > 30.0 -> 20
                megaPixels > 16.0 -> 8
                else -> 0
            }
        val extremeRatioPenalty = if (abs(ratio - TARGET_RATIO) > 1.2) 8 else 0
        return resolutionScore + cropScore + portraitBonus + variantBonus -
            hugeFilePenalty - hugePixelPenalty - extremeRatioPenalty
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
    private const val IDEAL_MEGAPIXELS = 4.0
    private const val TARGET_RATIO = 9.0 / 19.5
    private val BLOCKED_EXTENSIONS = setOf("gif", "webm", "mp4", "zip")
}
