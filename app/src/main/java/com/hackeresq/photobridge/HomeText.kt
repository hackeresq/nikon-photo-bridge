package com.hackeresq.photobridge

import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState

/** The lines under the two switches on the home screen. */
object HomeText {
    fun receiving(state: UiState): String {
        val count = if (state.received == 0) null else "${state.received} this session"
        val doing = when {
            !state.running -> "Off"
            state.serverError != null -> "Receiver error (${state.serverError})"
            state.uploading != null -> "Receiving ${state.uploading.name}"
            state.cameraConnected -> return count ?: "Ready. Shoot as usual."
            state.wifi == WifiStatus.CONNECTED && !state.direct -> "Connected via Wi-Fi (FTP)"
            state.wifi != WifiStatus.RESTING && !state.direct -> "Attempting to connect via Wi-Fi (FTP)"
            state.wifi != WifiStatus.CONNECTED && state.bluetooth != null -> "Asking the camera to turn on its Wi-Fi"
            state.wifi == WifiStatus.SEARCHING -> "Looking for the camera's Wi-Fi"
            state.wifi == WifiStatus.RESTING -> "Camera away, checking now and then"
            state.cameraProblem != null -> "${state.cameraProblem.removeSuffix(".")}. Trying again."
            else -> "Connecting to the camera"
        }
        return if (state.running && count != null) "${doing.removeSuffix(".")}. $count" else doing
    }

    /**
     * [sentAt] is the time of day of the last location, if there was one. [listening] is whether Android
     * looks out for the camera.
     */
    fun location(
        on: Boolean, paired: Boolean, ftp: Boolean, bridge: UiState, share: ShareState, sentAt: String?,
        listening: Boolean = false,
    ): String {
        val sent = sentAt?.let { "Last sent $it" }
        return when {
            share.pairOnly && share.phase != SharePhase.OFF -> "Pairing with the camera"
            bridge.running && ftp -> "Not while receiving over FTP"
            !paired -> "Pair your camera to use this"
            !on -> "Off"
            // The camera keeps one connection at a time.
            bridge.running -> if (sent != null) "$sent, paused on Wi-Fi" else "Paused on Wi-Fi"
            share.phase == SharePhase.SHARING -> sent ?: "Connected to the camera"
            share.phase == SharePhase.CONNECTING -> "Connecting to the camera"
            share.phase != SharePhase.OFF -> "Looking for the camera"
            !share.pairOnly && share.problem != null -> share.problem
            listening -> "${sent ?: "Not sent yet"}. Waiting for the camera."
            else -> "${sent ?: "Not sent yet"}. To look for the camera, switch this off and on."
        }
    }
}
