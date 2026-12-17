package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.MissingArtworkWindow
import org.junit.Assert.*
import org.junit.Test

class DeniedArtworkTest {
    @Test fun deniedCandidateIsReplacedBrieflyButOtherWorksOnTheSameHostRemainUsable() {
        var now = 0L
        val window = MissingArtworkWindow { now }
        val prefix = "https://w.wallhaven.cc/full/ab/wallhaven-"
        window.record(prefix + "ab0001.jpg", listOf(403))
        window.record(prefix + "ab0002.jpg", listOf(403, null))
        window.record(prefix + "ab0003.jpg", listOf(403, 503))
        window.record(prefix + "ab0004.jpg", listOf(404))
        assertEquals(setOf("wallhaven:ab0001", "wallhaven:ab0004"), window.keys())
        now += 90_001
        assertEquals(setOf("wallhaven:ab0004"), window.keys())
    }
}
