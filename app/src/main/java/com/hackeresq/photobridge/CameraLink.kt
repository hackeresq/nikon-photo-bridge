package com.hackeresq.photobridge

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Keeps the phone joined to the camera's own Wi-Fi network as a local-only link.
 *
 * The request names the camera's network specifically, so Android joins it even when a
 * network with internet (home Wi-Fi) is available, and mobile data or the other Wi-Fi
 * network keeps serving everything else. When the camera sleeps and its network goes
 * away, the request is issued again so the phone rejoins once the camera is back.
 *
 * With [restAfterMs] set, it stops searching after that long without the camera to save battery.
 * It then only checks briefly when the screen turns on and about every ten minutes.
 */
class CameraLink(
    context: Context,
    /** The networks the camera may be hosting, the likeliest first. They are tried in turn. */
    private val networks: (Settings) -> List<CameraNetwork>,
    private val listener: Listener,
    private val restAfterMs: Long? = null,
) {
    interface Listener {
        fun onSearching()
        fun onJoined(network: Network, properties: LinkProperties)
        fun onLeft()
        /** The camera has been away for a while, so the search is down to occasional checks. */
        fun onResting() = Unit
    }

    // Outlives the service this is used from. Android removes a service's own receivers when it ends, and
    // removing them again would crash the app.
    private val context = context.applicationContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var stopped = true
    private var retryDelayMs = FIRST_RETRY_MS
    private var quickSearches = 0

    // Main thread only. Times are elapsedRealtime, which keeps counting while the phone sleeps.
    /** Networks not found at their last known access point. */
    private val moved = mutableSetOf<String>()
    private var current: String? = null
    @get:VisibleForTesting val currentNetwork: String? get() = current
    private var tried = 0
    private var expectedUntil = 0L
    private var waiting: ConnectivityManager.NetworkCallback? = null
    private var searchUntil = Long.MAX_VALUE
    private var resting = false
    private var receiverRegistered = false

    private val wakeUps = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (resting) check(if (intent.action == Intent.ACTION_SCREEN_ON) SCREEN_ON_SEARCH_MS else 0)
        }
    }
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val checkAlarm by lazy {
        PendingIntent.getBroadcast(
            context, 0,
            Intent(ACTION_CHECK).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun start() {
        handler.post {
            stopped = false
            if (restAfterMs != null) {
                val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(ACTION_CHECK) }
                ContextCompat.registerReceiver(context, wakeUps, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                receiverRegistered = true
            }
            searchFully()
            request()
        }
    }

    /** Goes back to searching properly if it was resting. */
    fun wakeUp() {
        handler.post {
            if (stopped || !resting) return@post
            handler.removeCallbacksAndMessages(null)
            searchFully()
            request()
        }
    }

    /** Leaves the camera's network and looks for it again. */
    fun rejoin() {
        handler.post {
            if (stopped) return@post
            handler.removeCallbacksAndMessages(null)
            searchFully()
            request()
        }
    }

    /** The camera is about to start the network [ssid], so look for only that one for a while. */
    fun expect(ssid: String) {
        handler.post {
            current = ssid
            expectedUntil = SystemClock.elapsedRealtime() + EXPECT_MS
            if (stopped) return@post
            handler.removeCallbacksAndMessages(null)
            searchFully()
            request()
        }
    }

    fun stop() {
        handler.post {
            stopped = true
            handler.removeCallbacksAndMessages(null)
            if (receiverRegistered) context.unregisterReceiver(wakeUps)
            receiverRegistered = false
            alarms.cancel(checkAlarm)
            release()
        }
    }

    private fun searchFully() {
        resting = false
        retryDelayMs = FIRST_RETRY_MS
        quickSearches = 0
        tried = 0
        searchUntil = restAfterMs?.let { SystemClock.elapsedRealtime() + it } ?: Long.MAX_VALUE
    }

    private fun rest() {
        release()
        if (!resting) BridgeState.log("Camera away for a while, checking less often to save battery")
        resting = true
        listener.onResting()
        alarms.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + CHECK_INTERVAL_MS,
            checkAlarm,
        )
    }

    /** Looks for the camera at least once, for up to [forMs], without leaving the resting state. */
    private fun check(forMs: Long) {
        // Without a known access point Android would show its own dialog over whatever is open.
        if (networks(Settings.load(context)).none { it.bssid != null }) return rest()
        handler.removeCallbacksAndMessages(null)
        retryDelayMs = FIRST_RETRY_MS
        tried = 0
        searchUntil = SystemClock.elapsedRealtime() + forMs
        request()
    }

    private fun request() {
        if (stopped) return
        release()

        val options = options()
        val target = options.firstOrNull { it.ssid == current } ?: options.firstOrNull() ?: return
        val ssid = target.ssid
        current = ssid
        val accessPoint = target.bssid?.takeIf { ssid !in moved || resting || !appIsOpen() }
        val specifier = WifiNetworkSpecifier.Builder().apply {
            setSsid(ssid)
            if (target.key.isNotEmpty()) if (target.wpa3) setWpa3Passphrase(target.key) else setWpa2Passphrase(target.key)
            // Naming the exact access point lets Android reuse the earlier approval
            // instead of asking again each time the camera wakes up.
            accessPoint?.let { runCatching { setBssid(MacAddress.fromString(it)) } }
            // Checking the camera's last channel first is much quicker than scanning them all.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && target.frequency > 0) {
                runCatching { setPreferredChannelsFrequenciesMhz(intArrayOf(target.frequency)) }
            }
        }.build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            private var joined: Network? = null
            private val quiet = resting

            override fun onAvailable(network: Network) {
                joined = network
                handler.post {
                    if (callback !== this) return@post
                    waiting = null
                    moved.remove(ssid)
                    alarms.cancel(checkAlarm)
                    searchFully()
                }
                BridgeState.log("Joined the camera's Wi-Fi")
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
                handler.post { if (callback === this) searchFully() }
                scheduleRetry(this, found = true)
            }

            override fun onUnavailable() {
                if (!quiet) BridgeState.log("Camera Wi-Fi not found, will try again")
                if (!quiet) listener.onLeft()
                scheduleRetry(this, found = false)
            }
        }
        callback = cb
        if (!resting) listener.onSearching()
        try {
            connectivity.requestNetwork(request, cb)
            val quick = QUICK_SEARCHES_MS.getOrNull(quickSearches)
            if (quick != null && accessPoint != null && !resting) {
                // Android looks right away and then only every 10 seconds, which easily misses a camera that
                // is just starting. Asking again makes it look again. The waits get longer in case one that
                // is found takes a while to connect.
                quickSearches++
                waiting = cb
                searchAgain(cb, target, SystemClock.elapsedRealtime(), quick)
            } else if (options.size > 1) {
                waiting = cb
                // Android can wait for a network for good, so give up in time to try the next one. Leave
                // more time when it has to ask the user first.
                val patience = if (accessPoint != null) KNOWN_NETWORK_MS else NEW_NETWORK_MS
                handler.postDelayed({ if (waiting === cb && callback === cb) cb.onUnavailable() }, patience)
            }
        } catch (e: RuntimeException) {
            BridgeState.log("Could not request camera Wi-Fi: ${e.message}")
            scheduleRetry(cb, found = false)
        }
    }

    /** Asks again after [waitMs], or later once the network is there, as asking again would interrupt connecting. */
    private fun searchAgain(from: ConnectivityManager.NetworkCallback, target: CameraNetwork, since: Long, waitMs: Long) {
        var until = since + waitMs
        var seen = false
        val check = object : Runnable {
            override fun run() {
                if (waiting !== from || callback !== from) return
                val now = SystemClock.elapsedRealtime()
                val frequency = if (seen) null else nearbyFrequency(target.ssid, since)
                if (frequency != null) {
                    seen = true
                    until = now + CONNECT_MS
                    val channel = if (frequency == target.frequency) "the usual" else "another"
                    BridgeState.log("The camera's Wi-Fi is on, on $channel channel")
                }
                if (now >= until) request() else handler.postDelayed(this, SEEN_CHECK_MS)
            }
        }
        handler.postDelayed(check, SEEN_CHECK_MS)
    }

    /** The frequency of the network if Android has seen it after [since], or null. Does not start a search itself. */
    @Suppress("DEPRECATION")
    private fun nearbyFrequency(ssid: String, since: Long): Int? = try {
        val nearby: List<ScanResult>? = context.getSystemService(WifiManager::class.java).scanResults
        nearby.orEmpty().firstOrNull { it.SSID == ssid && it.timestamp / 1_000 >= since }?.frequency
    } catch (e: SecurityException) {
        null
    }

    /** Without a known access point Android would ask the user, which is best left until the app is open. */
    private fun options(): List<CameraNetwork> {
        val all = networks(Settings.load(context))
        val known = all.filter { it.bssid != null }
        return if (resting || (known.isNotEmpty() && !appIsOpen())) known else all
    }

    private fun scheduleRetry(from: ConnectivityManager.NetworkCallback, found: Boolean) {
        handler.post {
            if (stopped || callback !== from) return@post
            val options = options()
            if (!found && SystemClock.elapsedRealtime() >= expectedUntil) {
                tried++
                // With none of them found, the camera may be using another access point.
                if (tried >= options.size) options.mapTo(moved) { it.ssid }
                if (options.isNotEmpty()) {
                    current = options[(options.indexOfFirst { it.ssid == current } + 1) % options.size].ssid
                }
            }
            if (SystemClock.elapsedRealtime() >= searchUntil && tried >= options.size) return@post rest()
            val delay = retryDelayMs
            retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_MS)
            handler.postDelayed({ request() }, delay)
        }
    }

    private fun release() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        waiting = null
    }

    private companion object {
        const val FIRST_RETRY_MS = 500L
        const val MAX_RETRY_MS = 5_000L
        val QUICK_SEARCHES_MS = List(7) { 5_000L } + 12_000L
        const val SEEN_CHECK_MS = 1_000L
        const val CONNECT_MS = 10_000L
        const val EXPECT_MS = 45_000L
        const val KNOWN_NETWORK_MS = 15_000L
        const val NEW_NETWORK_MS = 45_000L
        const val SCREEN_ON_SEARCH_MS = 30_000L
        const val CHECK_INTERVAL_MS = 10 * 60_000L
        const val ACTION_CHECK = "com.hackeresq.photobridge.CHECK_FOR_CAMERA"
        const val PLACEHOLDER_BSSID = "02:00:00:00:00:00"
    }
}

/** Android only allows its approval dialog while the user is in the app, which is also the time to be quick. */
fun appIsOpen(): Boolean {
    val info = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(info)
    return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}

/** The phone's own address on this network. */
val LinkProperties.phoneIp: String?
    get() = linkAddresses.map { it.address }.firstIpv4()

/** The camera's address when it hosts the network: whoever handed the phone its own address. */
val LinkProperties.hostIp: String?
    get() = dhcpServerAddress?.hostAddress ?: routes.mapNotNull { it.gateway }.firstIpv4()

private fun List<InetAddress>.firstIpv4(): String? =
    firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress
