package com.hackeresq.photobridge.location

import android.Manifest
import android.os.Build

/** What Android has to allow before the app can find the camera and send it a location. */
object BluetoothAccess {
    val NEEDED = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
    )
    val ASKED = NEEDED + Manifest.permission.ACCESS_COARSE_LOCATION +
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyArray()
        }
}
