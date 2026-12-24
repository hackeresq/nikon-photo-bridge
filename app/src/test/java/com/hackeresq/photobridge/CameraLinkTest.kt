package com.hackeresq.photobridge

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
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
            context, "Z5_2_1234", "12345678", wpa3 = false,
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
        Settings.save(context, Settings(ssid = "Z5_2_1234", bssid = bssid))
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
}
