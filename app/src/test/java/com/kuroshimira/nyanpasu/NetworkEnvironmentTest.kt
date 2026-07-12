package com.kuroshimira.nyanpasu

import com.kuroshimira.nyanpasu.network.NetworkEnvironment
import com.kuroshimira.nyanpasu.network.NetworkRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkEnvironmentTest {

    @Test
    fun restricted_startsOfficialAndLearnsFromHealth() {
        val order = NetworkEnvironment.loliconMirrorOrder(NetworkRoute.RESTRICTED)
        assertTrue(order.first().contains("lolicon"))
    }

    @Test
    fun vpnDoesNotGuessCountryFromTransport() {
        val order = NetworkEnvironment.loliconMirrorOrder(NetworkRoute.VPN)
        assertTrue(order.first().contains("lolicon"))
    }

    @Test
    fun vpn_doesNotForcePixivMirror() {
        assertEquals(false, NetworkEnvironment.preferPixivMirrorFirst(NetworkRoute.VPN))
    }

    @Test
    fun restricted_prefersPixivMirror() {
        assertTrue(NetworkEnvironment.preferPixivMirrorFirst(NetworkRoute.RESTRICTED))
    }

    @Test
    fun normal_doesNotPreferPixivMirror() {
        assertEquals(false, NetworkEnvironment.preferPixivMirrorFirst(NetworkRoute.NORMAL))
    }

    @Test
    fun loliconRoutes_doNotContainRetiredYetalMirror() {
        NetworkRoute.entries.forEach { route ->
            assertEquals(
                listOf("https://api.lolicon.app/setu/v2"),
                NetworkEnvironment.loliconMirrorOrder(route),
            )
        }
    }
}
