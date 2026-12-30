package com.hackeresq.photobridge.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.DeviceFilter
import android.content.IntentSender
import android.content.pm.PackageManager
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hackeresq.photobridge.R

/**
 * Asks for what [CameraWatch] needs, one after the other. Create it together with the activity.
 * [onDone] gets null once everything is allowed, or else what to tell the user.
 */
class BackgroundAccess(private val activity: AppCompatActivity, private val onDone: (problem: Int?) -> Unit) {
    private val askBluetooth = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (allowed(*BluetoothAccess.NEEDED)) ask() else onDone(R.string.share_needs_access)
    }
    private val askLocation = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) ask() else onDone(R.string.background_denied)
    }
    private val askLink = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        onDone(if (it.resultCode == Activity.RESULT_OK) null else R.string.background_not_linked)
    }

    fun ask() {
        when {
            !PairingStore(activity).paired -> onDone(R.string.background_pair_first)
            !allowed(*BluetoothAccess.NEEDED) -> askBluetooth.launch(BluetoothAccess.ASKED)
            !allowed(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> explain()
            !CameraWatch.isLinked(activity) -> link()
            else -> onDone(null)
        }
    }

    private fun allowed(vararg permissions: String) = permissions.all {
        ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
    }

    /** Android opens a page of its settings for this one, which does not say what to choose or why. */
    private fun explain() {
        val option = activity.packageManager.backgroundPermissionOptionLabel
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.background_location_title)
            .setMessage(activity.getString(R.string.background_location_why, option))
            .setPositiveButton(R.string.background_continue) { _, _ ->
                askLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> onDone(R.string.background_denied) }
            .setOnCancelListener { onDone(R.string.background_denied) }
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun link() {
        val name = PairingStore(activity).cameraName
        val paired = activity.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .firstOrNull { CameraFinder.sameName(it.name, name) }
        // Android knows paired devices already. Otherwise the camera has to be on and nearby.
        val nearby = BluetoothLeDeviceFilter.Builder().setScanFilter(
            ScanFilter.Builder().setManufacturerData(NIKON, PairingStore(activity).identity.broadcast).build(),
        ).build()
        if (paired == null) {
            link(nearby) { onDone(R.string.background_not_linked) }
        } else {
            link(BluetoothDeviceFilter.Builder().setAddress(paired.address).build()) {
                link(nearby) { onDone(R.string.background_not_linked) }
            }
        }
    }

    private fun link(filter: DeviceFilter<*>, onFailed: () -> Unit) {
        val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(true).build()
        val callback = object : CompanionDeviceManager.Callback() {
            @Deprecated("Still called by newer versions, and the only one before Android 13")
            override fun onDeviceFound(chooser: IntentSender) {
                if (!activity.isDestroyed) askLink.launch(IntentSenderRequest.Builder(chooser).build())
            }

            override fun onFailure(error: CharSequence?) {
                if (!activity.isDestroyed) onFailed()
            }
        }
        try {
            activity.getSystemService(CompanionDeviceManager::class.java).associate(request, callback, null)
        } catch (e: RuntimeException) {
            onFailed()
        }
    }
}
