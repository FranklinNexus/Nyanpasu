package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import com.kuroshimira.nyanpasu.search.BooruPageCursors
import com.kuroshimira.nyanpasu.search.BooruPageSearch
import com.kuroshimira.nyanpasu.search.BooruPoolClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BooruPoolClientTest {

    private fun post(name: String, rating: String) = JSONObject()
        .put("file_url", "https://safebooru.org/images/$name.jpg")
        .put("width", 1200).put("height", 1800).put("rating", rating)

    @Test
    fun moeAndGelUseProviderPageNumbersAndKeepFiltersOnFollowUp() = runBlocking {
        for (moe in listOf(true, false)) {
            val urls = mutableListOf<String>()
            val pages = BooruPageSearch(fetchPosts = { url ->
                urls += url
                if (urls.size == 1) JSONArray().apply { repeat(24) { put(post("old", "s")) } }.toString()
                else {
                    val results = JSONArray().put(post("wrong-rating", "e")).put(post("new", "s"))
                    if (moe) results.toString() else JSONObject().put("post", results).toString()
                }
            }, cursors = BooruPageCursors())
            val accept: (String) -> Boolean = { !it.endsWith("/old.jpg") }
            val result = if (moe) BooruPoolClient.fetchMoebooru(listOf("cat rating:safe"), 0, accept, pages)
                else BooruPoolClient.fetchGelbooru(listOf("cat"), 0, accept, pages)
            assertEquals("https://safebooru.org/images/new.jpg", result)
            val param = if (moe) "&page=" else "&pid="
            assertEquals(if (moe) listOf("1", "2") else listOf("0", "1"), urls.map { it.substringAfterLast(param) })
            assertEquals(1, urls.map { it.substringBeforeLast(param) }.distinct().size)
        }
    }

    @Test
    fun shortOrFailedFirstPageMakesNoExtraRequests() = runBlocking {
        for (body in listOf(null, "[]", "null", """{"@attributes":{"count":"0"}}""", JSONArray().put(post("old", "s")).toString())) {
            val urls = mutableListOf<String>()
            val pages = BooruPageSearch(fetchPosts = { url -> urls += url; body }, cursors = BooruPageCursors())
            assertEquals("", BooruPoolClient.fetchGelbooru(listOf("cat"), 1, { false }, pages))
            assertEquals(1, urls.size)
            assertTrue(urls.single().endsWith("&pid=0"))
        }
    }

    @Test
    fun poolSharesOneExtraRequestAcrossQueriesAndRestoresProgressAfterRestart() = runBlocking {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test_pages", 0)
        val urls = mutableListOf<String>()
        val full = JSONArray().apply { repeat(24) { put(post("old", "s")) } }.toString()
        fun search(cursors: BooruPageCursors) = BooruPageSearch(fetchPosts = { url -> urls += url; full }, cursors = cursors)
        val pages = search(BooruPageCursors(prefs))
        val acceptNone: (String) -> Boolean = { false }
        assertEquals("", BooruPoolClient.fetchMoebooru(listOf("cat", "dog"), 0, acceptNone, pages))
        assertEquals("", BooruPoolClient.fetchGelbooru(listOf("cat"), 1, acceptNone, pages))
        assertEquals(listOf("page=1", "page=2", "page=1", "pid=0"), urls.map { it.substringAfterLast('&') })

        val restored = BooruPageSearch(fetchPosts = { url ->
            urls += url
            JSONArray().put(post("new", "s")).toString()
        }, cursors = BooruPageCursors(prefs))
        assertEquals("https://safebooru.org/images/new.jpg", BooruPoolClient.fetchMoebooru(listOf("cat"), 0, { true }, restored))
        assertTrue(urls.last().endsWith("&page=3"))
        // A short last page wraps. Subsequent jobs should see newly uploaded posts.
        BooruPoolClient.fetchMoebooru(listOf("cat"), 0, { true }, restored)
        assertTrue(urls.last().endsWith("&page=1"))
    }

    @Test
    fun normalizeMoeRating_mapsSingleLetterCodes() {
        assertEquals("safe", BooruPoolClient.normalizeMoeRating("s"))
        assertEquals("safe", BooruPoolClient.normalizeMoeRating("SAFE"))
        assertEquals("questionable", BooruPoolClient.normalizeMoeRating("q"))
        assertEquals("explicit", BooruPoolClient.normalizeMoeRating("e"))
        assertEquals("explicit", BooruPoolClient.normalizeMoeRating("explicit"))
    }

    @Test
    fun pureGelRating_allowsOnlyKnownSafeValues() {
        assertTrue(BooruPoolClient.gelRatingAllowed("general", r18Mode = 0))
        assertTrue(BooruPoolClient.gelRatingAllowed("safe", r18Mode = 0))
        assertFalse(BooruPoolClient.gelRatingAllowed("questionable", r18Mode = 0))
        assertFalse(BooruPoolClient.gelRatingAllowed("q", r18Mode = 0))
        assertFalse(BooruPoolClient.gelRatingAllowed("explicit", r18Mode = 0))
        assertFalse(BooruPoolClient.gelRatingAllowed("", r18Mode = 0))
        assertFalse(BooruPoolClient.gelRatingAllowed("unrated", r18Mode = 0))
        assertFalse(BooruPoolClient.gelRatingAllowed("unrated", r18Mode = 1))
        assertFalse(BooruPoolClient.gelRatingAllowed("unrated", r18Mode = 2))
    }

    @Test
    fun pureGelQuery_alwaysAddsGeneralConstraint() {
        assertEquals(
            "rating:questionable white_hair rating:general",
            BooruPoolClient.buildGelbooruTagQuery("rating:questionable white_hair", r18Mode = 0),
        )
        assertEquals(
            "white_hair",
            BooruPoolClient.buildGelbooruTagQuery("white_hair", r18Mode = 1),
        )
    }

    @Test
    fun pureGelFixture_rejectsQuestionableAndMissingRatings() {
        val response =
            JSONArray(
                """[
                    {"file_url":"https://safebooru.org/images/q.jpg","width":1200,"height":1800,"rating":"questionable"},
                    {"file_url":"https://safebooru.org/images/u.jpg","width":1200,"height":1800}
                ]""",
            )

        assertNull(BooruPoolClient.pickGelUrl(response, r18Mode = 0))
    }

    @Test
    fun pureGelFixture_acceptsGeneralRating() {
        val response =
            JSONArray(
                """[
                    {"file_url":"https://safebooru.org/images/g.jpg","width":1200,"height":1800,"rating":"general"}
                ]""",
            )

        assertEquals(
            "https://safebooru.org/images/g.jpg",
            BooruPoolClient.pickGelUrl(response, r18Mode = 0),
        )
    }

    @Test
    fun tbibFixture_buildsAllowedHttpsFileUrlFromDirectoryAndImage() {
        val response =
            JSONArray(
                """[
                    {
                        "directory":1575,
                        "image":"b51eee96d628e9d9ccbd2d97fda0fbb0073975cb.jpg",
                        "width":1254,
                        "height":1771,
                        "rating":"general"
                    }
                ]""",
            )

        val url =
            BooruPoolClient.pickGelUrl(
                response,
                r18Mode = 0,
                sourceBase = "https://tbib.org/index.php?page=dapi&s=post&q=index&json=1",
            )

        assertEquals(
            "https://tbib.org/images/1575/b51eee96d628e9d9ccbd2d97fda0fbb0073975cb.jpg",
            url,
        )
        assertTrue(WallpaperUrlPolicy.isAllowed(url.orEmpty()))
        assertNull(
            BooruPoolClient.pickGelUrl(
                response,
                r18Mode = 0,
                sourceBase = "https://safebooru.org/index.php?page=dapi&s=post&q=index&json=1",
            ),
        )
    }
}
