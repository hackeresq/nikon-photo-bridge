package com.hackeresq.photobridge.location

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.hackeresq.photobridge.BluetoothStep
import com.hackeresq.photobridge.BridgeState
import com.hackeresq.photobridge.CameraNetwork
import com.hackeresq.photobridge.Settings
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Asks the paired camera over Bluetooth to turn on its Wi-Fi. Only meant for when the user starts
 * something or has the app open: a camera that is asleep may answer as well, so asking over and over
 * would drain it.
 */
class WifiStarter(private val context: Context) {
    private val pairings = PairingStore(context)

    val possible: Boolean get() = obstacle == null

    /** Why the camera cannot be asked, or null if it can. */
    val obstacle: String?
        get() = when {
            !pairings.paired -> "the camera is not paired"
            ACCESS.any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED } ->
                "Bluetooth or precise location is not allowed"
            context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true -> "Bluetooth is off"
            else -> null
        }

    /**
     * Returns whether the camera was asked. [stillNeeded] is checked once the camera is found, and
     * [onNetwork] gets the network just before the camera turns it on. The camera also gets the phone's
     * location if that is shared, as Bluetooth ends once the Wi-Fi is on.
     */
    suspend fun ask(
        patient: Boolean, stillNeeded: () -> Boolean, onNetwork: (CameraNetwork) -> Unit,
    ): Boolean = coroutineScope {
        // Looked up while searching for the camera, so that it hardly takes extra time.
        val location = async {
            if (Settings.load(context).shareLocation) PhoneLocation(context).recent(SEARCH_MS) else null
        }
        try {
            ask(location, patient, stillNeeded, onNetwork)
        } finally {
            location.cancel()
        }
    }

    private suspend fun ask(
        location: Deferred<Fix?>, patient: Boolean, stillNeeded: () -> Boolean, onNetwork: (CameraNetwork) -> Unit,
    ): Boolean {
        val log = LocationShareService::log
        try {
            // The camera only shows up again once an earlier connection has ended.
            withTimeoutOrNull(SEARCH_MS) { LocationShareService.state.first { it.phase == SharePhase.OFF } }
            log("Asking the camera to turn on its Wi-Fi")
            val identity = pairings.identity
            val camera = withTimeoutOrNull(SEARCH_MS) {
                CameraFinder(context, log).findPaired(identity, pairings.cameraName)
            }
            if (camera == null) log("Camera not found")
            if (camera == null || !stillNeeded()) return false
            val connection = CameraConnection.openAs(context, camera.device, identity, log)
            BridgeState.update { if (it.bluetooth == null) it else it.copy(bluetooth = BluetoothStep.CONNECTED) }
            try {
                if (Settings.load(context).setClock) connection.setClock()
                connection.shareBeforeWifi(context, withTimeoutOrNull(LOCATION_MS) { location.await() })
                connection.turnOnWifi(patient) {
                    Settings.rememberBluetoothNetwork(context, it)
                    onNetwork(it)
                }
            } finally {
                connection.close()
            }
            return true
        } catch (e: IOException) {
            log(e.message.orEmpty())
        } catch (e: CameraRefused) {
            log(e.message.orEmpty())
        } catch (e: SecurityException) {
            log("Bluetooth access was taken away")
        }
        return false
    }

    companion object {
        /**
         * Runs [ask] now, and then again whenever the camera's Wi-Fi is not there while the app is open.
         * A camera that was switched off and on leaves its Wi-Fi off until it is asked. [ask] returns
         * whether the camera was reached, which gives it some time to start its Wi-Fi. It is told
         * whether that did not work the last time.
         */
        suspend fun keepAsking(joined: Flow<Boolean>, appIsOpen: () -> Boolean, ask: suspend (failed: Boolean) -> Boolean) {
            var failed = false
            while (true) {
                val asked = ask(failed)
                val worked = withTimeoutOrNull(if (asked) START_MS else RETRY_MS) { joined.first { it } }
                failed = asked && worked == null
                joined.first { !it }
                while (!appIsOpen()) delay(1_000)
            }
        }

        private const val START_MS = 30_000L
        private const val RETRY_MS = 1_000L
        private const val LOCATION_MS = 2_000L
        private const val SEARCH_MS = 20_000L
        private val ACCESS = listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
    }
}

/** Sends [fix] if location is shared. The camera confirms it, but a refusal does not get in the way of its Wi-Fi. */
internal suspend fun CameraConnection.shareBeforeWifi(context: Context, fix: Fix?) {
    if (!Settings.load(context).shareLocation) return
    if (fix == null) {
        LocationShareService.log("No location to send before turning on Wi-Fi")
        return
    }
    try {
        send(fix.copy(time = System.currentTimeMillis()))
        LocationShareService.update { it.copy(lastSent = System.currentTimeMillis()) }
        LocationShareService.log("The camera accepted the location")
    } catch (e: LocationRejected) {
        LocationShareService.log(e.message.orEmpty())
    }
}
