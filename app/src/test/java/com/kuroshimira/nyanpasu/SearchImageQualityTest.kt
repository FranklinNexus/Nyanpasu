package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.search.SearchImageQuality
import com.kuroshimira.nyanpasu.search.LoliconSearchClient
import com.kuroshimira.nyanpasu.network.NetworkRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchImageQualityTest {

    @Test
    fun selector_prefersRightSizedJpegOverSampleAndHugeOriginal() {
        val sample =
            SearchImageQuality.Asset(
                url = "https://img.example/sample.jpg",
                width = 1_500,
                height = 1_000,
                variant = SearchImageQuality.Variant.SAMPLE,
            )
        val jpeg =
            SearchImageQuality.Asset(
                url = "https://img.example/jpeg.jpg",
                width = 3_500,
                height = 2_333,
                variant = SearchImageQuality.Variant.JPEG,
            )
        val original =
            SearchImageQuality.Asset(
                url = "https://img.example/original.png",
                width = 12_000,
                height = 8_000,
                bytes = 40L * 1024L * 1024L,
                variant = SearchImageQuality.Variant.ORIGINAL,
            )

        assertEquals(jpeg, SearchImageQuality.chooseBest(listOf(sample, original, jpeg)))
    }

    @Test
    fun selector_rejectsAnimatedAndVerySmallAssets() {
        assertNull(
            SearchImageQuality.chooseBest(
                listOf(
                    SearchImageQuality.Asset("https://img.example/a.gif", 2_000, 3_000),
                    SearchImageQuality.Asset("https://img.example/a.jpg", 320, 480),
                ),
            ),
        )
    }

    @Test
    fun exactPhoneOriginalBeatsFourMegapixelSquareEvenAcrossRandomSelectionWindow() {
        // In a 1080×2400 crop the square only contributes 900×2000 pixels.
        val phone = SearchImageQuality.Asset("https://img.example/phone.png", 1080, 2400,
            variant = SearchImageQuality.Variant.ORIGINAL)
        val square = SearchImageQuality.Asset("https://img.example/square.jpg", 2000, 2000,
            variant = SearchImageQuality.Variant.JPEG)
        assertTrue(SearchImageQuality.score(phone)!! > SearchImageQuality.score(square)!! + 6)
    }

    @Test
    fun restrictedRoute_prefersUsableRegularAssetToLargeOriginal() {
        val regular =
            SearchImageQuality.Asset(
                "https://i.pximg.net/regular.jpg",
                800,
                1_200,
                variant = SearchImageQuality.Variant.REGULAR,
            )
        val original =
            SearchImageQuality.Asset(
                "https://i.pximg.net/original.png",
                2_400,
                3_600,
                variant = SearchImageQuality.Variant.ORIGINAL,
            )

        assertEquals(regular, LoliconSearchClient.selectAssetForRoute(regular, original, NetworkRoute.RESTRICTED))
    }
}
