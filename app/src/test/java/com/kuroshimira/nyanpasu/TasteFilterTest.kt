package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.BooruPoolClient
import com.kuroshimira.nyanpasu.search.TasteFilter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TasteFilterTest {
    @Test fun checksExactBooruTermsPixivTranslationsAndProviderFlags() {
        val rejected = listOf(
            JSONObject().put("tag_string", "1girl huge_breasts"),
            JSONObject().put("tag_string_general", "hand_drawn").put("tag_string_meta", "ai-assisted"),
            JSONObject().put("tags", JSONArray().put("猫/cat").put("ＡＩイラスト/AI illustration")),
            JSONObject().put("tags", JSONArray().put(JSONObject().put("name", "AI generated"))),
            JSONObject().put("tags", JSONArray().put("人物/超乳")),
            JSONObject().put("aiType", 2).put("tags", JSONArray().put("portrait")),
            JSONObject().put("is_ai_generated", true),
        )
        for (post in rejected) assertFalse(post.toString(), TasteFilter.allows(post, requireTags = false))
        val ordinary = JSONObject().put("tags", JSONArray().put("Ai Hoshino").put("large_breasts")
            .put("AIの遺電子").put("traditional media").put("Western artist").put("巨乳"))
        assertTrue(TasteFilter.allows(ordinary, requireTags = true))
    }

    @Test fun missingOrPlaceholderTagsAreNotEvidenceOnSensitiveRows() {
        for (tags in listOf(JSONObject.NULL, JSONArray(), JSONArray().put(JSONObject().put("id", 2)),
            "rating:explicit tagme artist_request", "r-18")) {
            val row = JSONObject().put("tags", tags)
            assertFalse(TasteFilter.allows(row, requireTags = true))
            assertTrue(TasteFilter.allows(row, requireTags = false))
        }
    }

    @Test fun gelPageSkipsHighlyRankedBlockedRowsAndUntaggedSensitiveRows() {
        fun row(name: String, tags: String?, height: Int) = JSONObject()
            .put("file_url", "https://xbooru.com/$name.jpg").put("width", 1440).put("height", height)
            .put("rating", "explicit").also { if (tags != null) it.put("tags", tags) }
        val page = JSONArray().put(row("ai", "1girl ai-generated", 3200))
            .put(row("unnamed", null, 3000)).put(row("extreme", "1girl gigantic_breasts", 3000))
            .put(row("selected", "portrait watercolor", 2100))
        assertEquals("https://xbooru.com/selected.jpg", BooruPoolClient.pickGelUrl(page, 1))
        assertNull(BooruPoolClient.pickGelUrl(page, 0))
    }
}
