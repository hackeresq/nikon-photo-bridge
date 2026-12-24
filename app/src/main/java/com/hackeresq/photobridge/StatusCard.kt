package com.hackeresq.photobridge

import android.text.format.DateFormat
import android.view.View
import com.hackeresq.photobridge.databinding.CardStatusBinding
import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState
import java.util.Date

/** The status box that Transfer and Remote share. */
fun CardStatusBinding.show(state: UiState, share: ShareState) {
    statusWifi.text = "Wi-Fi: " + when (state.wifi) {
        WifiStatus.OFF -> "bridge is off"
        WifiStatus.MANUAL -> "not managed by the app"
        WifiStatus.SEARCHING -> "looking for the camera's network"
        WifiStatus.RESTING -> "camera away, checking now and then"
        WifiStatus.CONNECTED -> "joined the camera's network"
    }
    statusCamera.text = "Camera: " + when {
        state.serverError != null -> "receiver error (${state.serverError})"
        !state.running -> "-"
        state.uploading != null -> "sending ${state.uploading.name}"
        state.cameraConnected -> "connected"
        state.cameraProblem != null -> "not connected. ${state.cameraProblem.removeSuffix(".")}. Trying again."
        else -> "not connected"
    }
    statusCount.text = "Received this session: ${state.received}"
    val sent = share.lastSent?.let { DateFormat.getTimeFormat(root.context).format(Date(it)) }
    val sharing = share.phase != SharePhase.OFF && !share.pairOnly
    statusLocation.visibility = if (sent != null || sharing) View.VISIBLE else View.GONE
    statusLocation.text = "Location: " + when {
        sent == null -> "looking for the camera over Bluetooth"
        sharing -> "sharing over Bluetooth, last sent at $sent"
        else -> "last sent at $sent"
    }
}
