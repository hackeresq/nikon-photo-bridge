package com.hackeresq.photobridge.location

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.hackeresq.photobridge.CameraNetwork
import com.hackeresq.photobridge.Settings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Asks the paired camera over Bluetooth to turn on its Wi-Fi. Only meant for when the user starts
 * something: a camera that is asleep may answer as well, so asking over and over would drain it.
 */
class WifiStarter(private val context: Context) {
    private val pairings = PairingStore(context)

    /** False if the camera was never paired, or Bluetooth is off or not allowed. */
    val possible: Boolean
        get() = pairings.paired && ACCESS.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        } && context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    /**
     * Returns whether the camera was asked. [stillNeeded] is checked once the camera is found, and
     * [onNetwork] gets the network just before the camera turns it on.
     */
    suspend fun ask(stillNeeded: () -> Boolean, onNetwork: (CameraNetwork) -> Unit): Boolean {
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
            try {
                if (Settings.load(context).setClock) connection.setClock()
                connection.turnOnWifi {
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

    private companion object {
        const val SEARCH_MS = 20_000L
        val ACCESS = listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
    }
}
