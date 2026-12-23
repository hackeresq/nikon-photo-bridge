package com.hackeresq.photobridge

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

data class NearbyNetwork(val ssid: String, val bssid: String, val wpa3Only: Boolean, val level: Int, val frequency: Int = 0) {
    companion object {
        /** One entry per network name, strongest signal first, with likely Nikon cameras on top. */
        fun from(results: List<NearbyNetwork>): List<NearbyNetwork> = results
            .filter { it.ssid.isNotBlank() }
            .sortedByDescending { it.level }
            .distinctBy { it.ssid }
            .sortedByDescending { looksLikeCamera(it.ssid) }

        fun looksLikeCamera(ssid: String): Boolean =
            ssid.contains("nikon", ignoreCase = true) || Regex("^Z_?\\d.*").matches(ssid)

        /** True when a network accepts WPA3 but not WPA2. */
        fun isWpa3Only(capabilities: String): Boolean =
            capabilities.contains("SAE") && !capabilities.contains("PSK")
    }
}

/**
 * Lets the user choose from nearby Wi-Fi networks, asking for location access if needed.
 * Create it while the activity is being constructed, as permission requests require.
 */
class WifiPicker(private val context: AppCompatActivity, private val onPicked: (NearbyNetwork) -> Unit) {
    private val wifi by lazy { context.applicationContext.getSystemService(WifiManager::class.java) }
    private val askLocation =
        context.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPreciseLocation()) open() else toast(R.string.location_needed)
        }
    private var dialog: AlertDialog? = null

    private val scanFinished = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            unregister()
            showResults()
        }
    }
    private var registered = false

    fun choose() {
        if (hasPreciseLocation()) {
            open()
        } else {
            askLocation.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
    }

    private fun hasPreciseLocation() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun toast(message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private fun open() {
        close()
        if (!context.getSystemService(LocationManager::class.java).isLocationEnabled) {
            toast(R.string.location_off)
            return
        }
        ContextCompat.registerReceiver(
            context,
            scanFinished,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_EXPORTED,
        )
        registered = true
        @Suppress("DEPRECATION")
        val scanning = wifi.startScan()
        if (scanning) {
            show(
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.pick_wifi_title)
                    .setMessage(R.string.scanning),
            )
        } else {
            // Android limits how often apps may scan. Fall back to its most recent results.
            unregister()
            showResults()
        }
    }

    fun close() {
        unregister()
        dialog?.dismiss()
        dialog = null
    }

    private fun unregister() {
        if (registered) context.unregisterReceiver(scanFinished)
        registered = false
    }

    private fun showResults() {
        val networks = try {
            NearbyNetwork.from(wifi.scanResults.map(::toNetwork))
        } catch (e: SecurityException) {
            close()
            toast(R.string.location_needed)
            return
        }
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.pick_wifi_title)
            .setPositiveButton(R.string.scan_again) { _, _ -> open() }
        if (networks.isEmpty()) {
            builder.setMessage(R.string.scan_empty)
        } else {
            builder.setItems(networks.map { it.ssid }.toTypedArray()) { _, i -> onPicked(networks[i]) }
        }
        show(builder)
    }

    private fun show(builder: MaterialAlertDialogBuilder) {
        dialog?.dismiss()
        dialog = builder
            .setNegativeButton(R.string.cancel, null)
            .setOnCancelListener { unregister() }
            .show()
            .also { shown -> shown.setOnDismissListener { if (dialog === shown) unregister() } }
    }

    @Suppress("DEPRECATION")
    private fun toNetwork(result: ScanResult) = NearbyNetwork(
        ssid = result.SSID.orEmpty(),
        bssid = result.BSSID.orEmpty(),
        wpa3Only = NearbyNetwork.isWpa3Only(result.capabilities.orEmpty()),
        level = result.level,
        frequency = result.frequency,
    )
}
