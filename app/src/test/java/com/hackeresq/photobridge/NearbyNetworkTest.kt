package com.hackeresq.photobridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyNetworkTest {
    private fun net(ssid: String, level: Int, bssid: String = "$ssid$level") =
        NearbyNetwork(ssid, bssid, wpa3Only = false, level = level)

    @Test
    fun putsCamerasFirstAndKeepsTheStrongestOfEachName() {
        val list = NearbyNetwork.from(
            listOf(net("Home", -40), net("Home", -70), net("", -30), net("NIKON_Z5_2", -60), net("Cafe", -80)),
        )
        assertEquals(listOf("NIKON_Z5_2", "Home", "Cafe"), list.map { it.ssid })
        assertEquals(-40, list[1].level)
    }

    @Test
    fun onlyFlagsNetworksThatRejectWpa2() {
        assertTrue(NearbyNetwork.isWpa3Only("[RSN-SAE-CCMP][ESS]"))
        assertFalse(NearbyNetwork.isWpa3Only("[RSN-PSK+SAE-CCMP][ESS]"))
        assertFalse(NearbyNetwork.isWpa3Only("[WPA2-PSK-CCMP][ESS]"))
    }
}
