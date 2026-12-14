package com.kuroshimira.nyanpasu.search

/** David Revoy's CC BY 4.0 Pepper&Carrot artwork: a reviewed, finite pool for untagged PURE mode. */
internal object PepperCarrotSource {
    const val HOST = "www.peppercarrot.com"
    private const val BASE = "https://www.peppercarrot.com/0_sources/0ther"

    private data class Art(val original: String, val preview: String, val bundled: String?)

    private fun piece(name: String, sketch: Boolean = false, local: String? = null): Art {
        val album = if (sketch) "sketchbook" else "artworks"
        val filename = name + "_by-David-Revoy.jpg"
        return Art("$BASE/$album/hi-res/$filename", "$BASE/$album/low-res/$filename", local?.let { "portrait_reserve/$it.webp" })
    }

    // Original JPEG dimensions and composition checked against the author's gallery. Some
    // "vertical cover" files actually contain wraparound covers, hence no directory scraping.
    private val pieces = listOf(
        piece("2014-06-14_pepper_first-artwork"),
        piece("2015-02-17_shichimi-concept-art"),
        piece("2015-05-13_coriander_concept-art", local = "coriander"),
        piece("2016-02-24_vertical-cover_remake", local = "flight"),
        piece("2017-03-14_rainy-days", local = "rainy-days"),
        piece("2017-06-23_portrait-of-Pepper", local = "pepper"),
        piece("2018-04-30_A_witch-of-Magmah", local = "magmah"),
        piece("2018-11-22_vertical-cover-book-three"),
        piece("2021-01-25_vertical-cover-book-four"),
        piece("2021-10-10_Pepper"),
        piece("2022-12-07_it-s-decorating-time"),
        piece("2025-03-21_A-Dreamer-s-Lake", local = "dreamers-lake"),
        piece("2017-10-02_inktober2017_divided", sketch = true),
        piece("2017-10-07_inktober2017_shy", sketch = true),
        piece("2017-10-26_inktober2017_squeak", sketch = true),
        piece("2017-10-28_inktober2017_fall", sketch = true),
        piece("2019-02-25_warrior-character-design", sketch = true),
        piece("2019-10-25_portrait-shichimi", sketch = true, local = "shichimi"),
        piece("2020-01-10_pepper-with-a-drink", sketch = true),
        piece("2020-01-23_research-for-older-Pepper-character-design", sketch = true),
        piece("2020-01-27_Pepper-growing_character-design", sketch = true),
        piece("2021-04-11_Episode-35_Torreya-Color-Test", sketch = true),
        piece("2023-12-02_young-wasabi", sketch = true, local = "wasabi"),
    )
    private val originals = pieces.associateBy { it.original }
    private val previews = pieces.associateBy { it.preview }
    private val onlineOrder = ArrayDeque(pieces.shuffled())
    private val bundledOrder = ArrayDeque(pieces.filter { it.bundled != null }.shuffled())

    // Keep different simultaneous home and lock calls moving through the catalogue; the
    // caller's persistent history remains authoritative after restarts and after wraparound.
    @Synchronized
    fun fetch(acceptCandidate: (String) -> Boolean): String = next(onlineOrder, acceptCandidate)

    @Synchronized
    fun fetchBundled(acceptCandidate: (String) -> Boolean): String = next(bundledOrder, acceptCandidate)

    private fun next(order: ArrayDeque<Art>, accept: (String) -> Boolean): String {
        repeat(order.size) {
            val item = order.removeFirst()
            order.addLast(item)
            if (accept(item.original)) return item.original
        }
        return ""
    }

    fun preview(original: String): String? = originals[original]?.preview
    fun bundledAsset(original: String): String? = originals[original]?.bundled
    fun isOriginal(url: String): Boolean = url in originals
    fun isPreview(url: String): Boolean = url in previews
}
