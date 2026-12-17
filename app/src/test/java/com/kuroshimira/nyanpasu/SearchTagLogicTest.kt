package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.BooruPoolClient
import com.kuroshimira.nyanpasu.search.DanbooruSearchClient
import com.kuroshimira.nyanpasu.search.SearchNicheRegistry
import com.kuroshimira.nyanpasu.search.TagExpander
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTagLogicTest {

    @Test
    fun chineseSingleCharacterAliasDoesNotReplaceRequiredSportsTag() {
        assertTrue(TagExpander.expand(arrayOf("足球", "白毛")).all { it == listOf("soccer", "white_hair") })
        assertTrue(TagExpander.expand(arrayOf("足")).flatten().any { "foot_focus" in it })
    }

    @Test
    fun franchiseExpansion_preservesModifierTags() {
        val variants = TagExpander.expand(arrayOf("原神", "白毛"))

        assertTrue(variants.isNotEmpty())
        assertTrue(variants.all { "white_hair" in it })
        assertTrue(variants.all { it.size == 2 })
    }

    @Test
    fun shortNicheMarkers_matchWholeTokensOnly() {
        val yuri = SearchNicheRegistry.specs.single { it.id == "yuri" }
        val yaoi = SearchNicheRegistry.specs.single { it.id == "yaoi" }

        assertFalse(yuri.matchesIntentBlob("glasses"))
        assertFalse(yaoi.matchesIntentBlob("blue_archive"))
        assertTrue(yuri.matchesIntentBlob("gl|white_hair"))
    }

    @Test
    fun booruCandidates_keepRequiredTagIntersection() {
        assertEquals(
            listOf("genshin_impact white_hair"),
            BooruPoolClient.buildTagCandidates(listOf("Genshin_Impact", "white_hair")),
        )
    }

    @Test
    fun booruCandidates_expandAliasesWithoutDroppingOtherRequiredTags() {
        assertEquals(
            listOf("furry white_hair", "kemono white_hair"),
            BooruPoolClient.buildTagCandidates(listOf("furry|kemono", "white_hair")),
        )
    }

    @Test
    fun gelbooruQuery_preservesRequiredTagIntersection() {
        assertEquals(
            "genshin_impact white_hair",
            BooruPoolClient.normalizeGelbooruTagQuery("Genshin_Impact   white_hair"),
        )
    }

    @Test
    fun danbooruQuery_removesUnsupportedRandomOrderAndRejectsTooManyTags() {
        assertEquals(
            "rating:general white_hair",
            DanbooruSearchClient.buildTagQuery(listOf("rating:general", "order:random", "white_hair")),
        )
        assertEquals(null, DanbooruSearchClient.buildTagQuery(listOf("one", "two", "three")))
    }

    @Test
    fun furryExpansion_neverSubstitutesBroadAnimalEarsTag() {
        val variants = TagExpander.expand(arrayOf("furry"))

        assertTrue(variants.isNotEmpty())
        assertTrue(variants.flatten().none { "animal_ears" in it })
        assertTrue(variants.flatten().all { "furry" in it || "kemono" in it })
    }

    @Test
    fun franchiseQualifiedCharacterTag_isNotRemovedByAliasSubstring() {
        val exactTag = "keqing_(genshin_impact)"
        val variants = TagExpander.expand(arrayOf(exactTag))

        assertTrue(variants.isNotEmpty())
        assertTrue(variants.all { exactTag in it })
    }
}
