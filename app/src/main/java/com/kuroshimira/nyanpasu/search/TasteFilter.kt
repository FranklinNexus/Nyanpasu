package com.kuroshimira.nyanpasu.search

import java.text.Normalizer
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** A row-local check of provider metadata, not an image classifier. No author or nationality blocks. */
internal object TasteFilter {
    private val separators = Regex("[\\s_‐‑–—-]+")
    private val booruSeparators = Regex("[\\s,;]+")
    private val blocked = setOf(
        "ai", "ai_art", "ai_artwork", "ai_illustration", "ai_generated", "ai_generated_art",
        "ai_assisted", "ai_assisted_art", "ai_drawing", "ai_generated_illustration", "ai_generated_image",
        "generative_ai", "stable_diffusion",
        "stablediffusion", "novelai", "novelai_diffusion", "nai_diffusion", "midjourney",
        "ai生成", "ai绘画", "ai繪畫", "ai绘图", "ai繪圖", "ai作画", "aiイラスト", "aiアート",
        "ai生成イラスト", "aiイラストレーション", "ai絵", "人工智能绘画", "人工智慧繪圖",
        "exaggerated_proportions", "impossible_anatomy", "hyper_breasts", "hyper_ass", "hyper_penis",
        "huge_breasts", "gigantic_breasts", "impossibly_large_breasts", "gigantic_ass",
        "gigantic_penis", "gigantic_testicles", "impossibly_large_ass", "impossibly_large_penis",
        "breasts_bigger_than_head", "breasts_bigger_than_body", "absurdly_large_breasts",
        "爆乳", "爆胸", "超乳", "奇乳", "極端な爆乳", "超巨乳",
    )
    private val uninformative = setOf("tagme", "tag_me", "unknown", "untagged", "general", "safe", "sfw", "nsfw", "r18", "r_18")

    fun allows(post: JSONObject, requireTags: Boolean): Boolean {
        // Pixiv's illustAIType / Lolicon's aiType: 2 = AI generated; 0 means unknown.
        if (post.optInt("aiType", 0) == 2 || post.optInt("illustAIType", 0) == 2 ||
            post.optBoolean("is_ai_generated") || post.optBoolean("ai_generated")) return false
        var hasContent = false
        fun accept(label: String): Boolean {
            for (part in label.split('/', '／', ',', '，', ';', '；')) {
                val tag = Normalizer.normalize(part, Normalizer.Form.NFKC).trim()
                    .removePrefix("#").lowercase(Locale.ROOT).replace(separators, "_")
                if (tag in blocked) return false
                if (tag.isNotBlank() && tag != "null" && tag !in uninformative && !tag.startsWith("rating:") &&
                    !tag.endsWith("_request")) hasContent = true
            }
            return true
        }
        for (field in listOf("tags", "tag_string", "tag_string_general", "tag_string_meta")) {
            when (val tags = post.opt(field)) {
                is String -> if (tags.split(booruSeparators).any { !accept(it) }) return false
                is JSONArray -> for (i in 0 until tags.length()) {
                    val item = tags.opt(i)
                    val label = when (item) {
                        is String -> item
                        is JSONObject -> item.opt("name") as? String ?: continue
                        else -> continue
                    }
                    if (!accept(label)) return false
                }
            }
        }
        return hasContent || !requireTags
    }
}
