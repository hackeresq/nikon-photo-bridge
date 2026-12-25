package com.hackeresq.photobridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.SystemClock
import com.hackeresq.photobridge.location.WifiStarter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CameraLinkTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val network = shadowOf(context.getSystemService(ConnectivityManager::class.java))
    private val seen = mutableListOf<String>()
    private val link by lazy {
        CameraLink(
            context, networks = Settings::directNetworks,
            listener = object : CameraLink.Listener {
                override fun onSearching() { seen += "searching" }
                override fun onJoined(network: Network, properties: LinkProperties) { seen += "joined" }
                override fun onLeft() = Unit
                override fun onResting() { seen += "resting" }
            },
            restAfterMs = Duration.ofMinutes(15).toMillis(),
        )
    }

    private fun idle(time: Duration = Duration.ZERO) = shadowOf(Looper.getMainLooper()).idleFor(time)
    private fun requests() = network.networkCallbacks.size
    private fun notFound() {
        network.networkCallbacks.single().onUnavailable()
        idle()
    }

    private fun startAndRest(bssid: String? = "aa:bb:cc:dd:ee:ff") {
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678", bssid = bssid))
        link.start()
        idle()
        assertEquals(1, requests())
        notFound()
        assertTrue("still searching", "resting" !in seen)
        idle(Duration.ofMinutes(16))
        notFound()
        assertEquals("resting", seen.last())
        assertEquals(0, requests())
    }

    private fun screenOn() {
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        idle()
    }

    @After
    fun stop() {
        link.stop()
        idle()
    }

    @Test
    fun canStopAfterItsServiceIsGone() {
        // Android has already removed the receivers of a service that has ended.
        val service = object : ContextWrapper(context) {
            override fun unregisterReceiver(receiver: BroadcastReceiver?) =
                throw IllegalArgumentException("Receiver not registered")
        }
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678"))
        val listener = object : CameraLink.Listener {
            override fun onSearching() = Unit
            override fun onJoined(network: Network, properties: LinkProperties) = Unit
            override fun onLeft() = Unit
        }
        val link = CameraLink(service, Settings::directNetworks, listener, restAfterMs = 60_000)
        link.start()
        idle()
        link.stop()
        idle()
        assertEquals(0, requests())
    }

    @Test
    fun looksAgainWhenTheScreenTurnsOn() {
        startAndRest()
        screenOn()
        assertEquals(1, requests())
        idle(Duration.ofMinutes(1))
        notFound()
        assertEquals("goes back to resting", 0, requests())
    }

    @Test
    fun looksAgainEveryTenMinutes() {
        ShadowAlarmManager.setAutoSchedule(true)
        startAndRest()
        idle(Duration.ofMinutes(11))
        assertEquals(1, requests())
        notFound()
        assertEquals(0, requests())
        idle(Duration.ofMinutes(11))
        assertEquals(1, requests())
    }

    @Test
    fun searchesProperlyWhenTheAppIsOpened() {
        startAndRest()
        link.wakeUp()
        idle()
        assertEquals("searching", seen.last())
        assertEquals(1, requests())
    }

    @Test
    fun doesNotTriggerTheApprovalDialogWhileResting() {
        startAndRest(bssid = null)
        screenOn()
        assertEquals(0, requests())
    }

    @Test
    fun triesBothOfTheCamerasNetworks() {
        val asked = { shadowOf(Looper.getMainLooper()).idle(); link.currentNetwork }
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678"))
        Settings.rememberBluetoothNetwork(context, CameraNetwork("Z5_2_1234_SnapBridge", "87654321"))
        link.start()
        assertEquals("Z5_2_1234_SnapBridge", asked())
        idle(Duration.ofSeconds(46))
        assertEquals("gives up without an answer from Android", "Z5_2_1234", asked())
        idle(Duration.ofSeconds(1))
        notFound()
        assertEquals("Z5_2_1234_SnapBridge", asked())
    }

    @Test
    fun waitsForTheNetworkTheCameraIsStarting() {
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678", bssid = "aa:bb:cc:dd:ee:ff"))
        link.start()
        idle()
        assertEquals("Z5_2_1234", link.currentNetwork)
        Settings.rememberBluetoothNetwork(context, CameraNetwork("Z5_2_1234_SnapBridge", "87654321"))
        link.expect("Z5_2_1234_SnapBridge")
        idle()
        repeat(3) {
            notFound()
            assertEquals("Z5_2_1234_SnapBridge", link.currentNetwork)
            idle(Duration.ofSeconds(5))
        }
        idle(Duration.ofSeconds(31))
        notFound()
        assertEquals("falls back in the end", "Z5_2_1234", link.currentNetwork)
    }

    @Test
    fun looksMoreOftenAtFirst() {
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678", bssid = "aa:bb:cc:dd:ee:ff"))
        link.start()
        idle()
        val asked = mutableListOf(network.networkCallbacks.single())
        repeat(120) {
            idle(Duration.ofSeconds(1))
            network.networkCallbacks.single().let { if (it !== asked.last()) asked += it }
        }
        assertEquals("then leaves it to Android", 6, asked.size)
        link.expect("Z5_2_1234")
        idle()
        val expected = network.networkCallbacks.single()
        idle(Duration.ofSeconds(6))
        assertTrue("again when the camera starts its Wi-Fi", network.networkCallbacks.single() !== expected)
    }

    @Test
    fun doesNotInterruptConnectingToANetworkThatIsThere() {
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678", bssid = "aa:bb:cc:dd:ee:ff"))
        link.start()
        idle()
        val asked = network.networkCallbacks.single()
        idle(Duration.ofSeconds(3))
        @Suppress("DEPRECATION")
        val nearby = ScanResult().apply {
            SSID = "Z5_2_1234"
            timestamp = SystemClock.elapsedRealtime() * 1_000
        }
        shadowOf(context.getSystemService(WifiManager::class.java)).setScanResults(listOf(nearby))
        idle(Duration.ofSeconds(8))
        assertTrue("has time to connect", network.networkCallbacks.single() === asked)
        idle(Duration.ofSeconds(5))
        assertTrue("but not for good", network.networkCallbacks.single() !== asked)
    }

    @Test
    fun asksForWifiAgainAfterThePowerWasOff() {
        val joined = MutableStateFlow(false)
        var open = true
        var asked = 0
        var lastFailed = false
        val asking = CoroutineScope(Dispatchers.Main).launch {
            WifiStarter.keepAsking(joined, { open }) { failed -> asked++; lastFailed = failed; true }
        }
        try {
            idle()
            assertEquals(1, asked)
            joined.value = true
            idle(Duration.ofMinutes(5))
            assertEquals("not while connected", 1, asked)
            joined.value = false
            idle()
            assertEquals("the camera went away", 2, asked)
            assertFalse(lastFailed)
            idle(Duration.ofSeconds(20))
            assertEquals("gives it time to start", 2, asked)
            open = false
            idle(Duration.ofMinutes(5))
            assertEquals("leaves a sleeping camera alone", 2, asked)
            open = true
            idle(Duration.ofSeconds(2))
            assertEquals("the app was opened", 3, asked)
            assertTrue("the Wi-Fi did not come up", lastFailed)
        } finally {
            asking.cancel()
        }
    }

    @Test
    fun startsWithTheNetworkUsedLast() {
        Settings.save(context, Settings(ssid = "Z5_2_1234", wifiKey = "12345678"))
        Settings.rememberBluetoothNetwork(context, CameraNetwork("Z5_2_1234_SnapBridge", "87654321"))
        fun names() = Settings.load(context).directNetworks().map { it.ssid }
        assertEquals(listOf("Z5_2_1234_SnapBridge", "Z5_2_1234"), names())
        Settings.rememberAccessPoint(context, "Z5_2_1234", "aa:bb:cc:dd:ee:ff", 2437)
        assertEquals(listOf("Z5_2_1234", "Z5_2_1234_SnapBridge"), names())
        assertEquals("aa:bb:cc:dd:ee:ff", Settings.load(context).bssid)
        Settings.rememberAccessPoint(context, "Z5_2_1234_SnapBridge", "aa:bb:cc:dd:ee:00", 2412)
        assertEquals("aa:bb:cc:dd:ee:00", Settings.load(context).directNetworks().first().bssid)
        assertEquals("87654321", Settings.load(context).directNetworks().first().key)
    }
}
