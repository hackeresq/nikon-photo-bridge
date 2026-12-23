package com.hackeresq.photobridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Keeps the phone joined to the camera's own Wi-Fi network as a local-only link.
 *
 * The request names the camera's network specifically, so Android joins it even when a
 * network with internet (home Wi-Fi) is available, and mobile data or the other Wi-Fi
 * network keeps serving everything else. When the camera sleeps and its network goes
 * away, the request is issued again so the phone rejoins once the camera is back.
 */
class CameraLink(
    private val context: Context,
    private val ssid: String,
    private val passphrase: String,
    private val wpa3: Boolean,
    private val listener: Listener,
) {
    interface Listener {
        fun onSearching()
        fun onJoined(network: Network, properties: LinkProperties)
        fun onLeft()
    }

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var stopped = true
    private var retryDelayMs = FIRST_RETRY_MS
    @Volatile private var trustKnownAccessPoint = true

    fun start() {
        handler.post {
            stopped = false
            retryDelayMs = FIRST_RETRY_MS
            request()
        }
    }

    fun stop() {
        handler.post {
            stopped = true
            handler.removeCallbacksAndMessages(null)
            release()
        }
    }

    private fun request() {
        if (stopped) return
        release()

        val known = Settings.load(context).takeIf { it.ssid == ssid }
        val specifier = WifiNetworkSpecifier.Builder().apply {
            setSsid(ssid)
            if (wpa3) setWpa3Passphrase(passphrase) else setWpa2Passphrase(passphrase)
            // Naming the exact access point lets Android reuse the earlier approval
            // instead of asking again each time the camera wakes up.
            known?.bssid?.takeIf { trustKnownAccessPoint }?.let { runCatching { setBssid(MacAddress.fromString(it)) } }
            // Checking the camera's last channel first is much quicker than scanning them all.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && known != null && known.frequency > 0) {
                runCatching { setPreferredChannelsFrequenciesMhz(intArrayOf(known.frequency)) }
            }
        }.build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            private var joined: Network? = null

            override fun onAvailable(network: Network) {
                joined = network
                trustKnownAccessPoint = true
                retryDelayMs = FIRST_RETRY_MS
                BridgeState.log("Joined camera Wi-Fi \"$ssid\"")
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val info = capabilities.transportInfo as? WifiInfo ?: return
                Settings.rememberAccessPoint(
                    context, ssid,
                    bssid = info.bssid?.takeIf { it != PLACEHOLDER_BSSID },
                    frequency = info.frequency,
                )
            }

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                listener.onJoined(network, properties)
            }

            override fun onLost(network: Network) {
                if (joined != network) return
                joined = null
                BridgeState.log("Camera Wi-Fi went away")
                listener.onLeft()
                scheduleRetry(this)
            }

            override fun onUnavailable() {
                BridgeState.log("Camera Wi-Fi not found, will try again")
                // The camera may use another access point for its other connection mode.
                trustKnownAccessPoint = false
                listener.onLeft()
                scheduleRetry(this)
            }
        }
        callback = cb
        listener.onSearching()
        try {
            connectivity.requestNetwork(request, cb)
        } catch (e: RuntimeException) {
            BridgeState.log("Could not request camera Wi-Fi: ${e.message}")
            scheduleRetry(cb)
        }
    }

    private fun scheduleRetry(from: ConnectivityManager.NetworkCallback) {
        handler.post {
            if (stopped || callback !== from) return@post
            val delay = retryDelayMs
            retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_MS)
            handler.postDelayed({ request() }, delay)
        }
    }

    private fun release() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
    }

    private companion object {
        const val FIRST_RETRY_MS = 500L
        const val MAX_RETRY_MS = 5_000L
        const val PLACEHOLDER_BSSID = "02:00:00:00:00:00"
    }
}

/** The phone's own address on this network. */
val LinkProperties.phoneIp: String?
    get() = linkAddresses.map { it.address }.firstIpv4()

/** The camera's address when it hosts the network: whoever handed the phone its own address. */
val LinkProperties.hostIp: String?
    get() = dhcpServerAddress?.hostAddress ?: routes.mapNotNull { it.gateway }.firstIpv4()

private fun List<InetAddress>.firstIpv4(): String? =
    firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress
