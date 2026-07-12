package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.WallpaperUrlPolicy
import com.kuroshimira.nyanpasu.search.BooruPoolClient
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BooruPoolClientTest {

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
