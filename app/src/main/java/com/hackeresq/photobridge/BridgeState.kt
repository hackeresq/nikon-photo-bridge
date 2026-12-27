package com.hackeresq.photobridge

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter

enum class WifiStatus { OFF, MANUAL, SEARCHING, RESTING, CONNECTED }

enum class BluetoothStep { LOOKING, CONNECTED }

data class UiState(
    val running: Boolean = false,
    /** The app fetches photos over the camera's smart device connection, instead of FTP. */
    val direct: Boolean = false,
    /** Connected for past photos while receiving is off. New photos stay on the camera, and it ends by itself. */
    val onlyPast: Boolean = false,
    /** Why the app could not connect to the camera directly. It keeps trying. */
    val cameraProblem: String? = null,
    val wifi: WifiStatus = WifiStatus.OFF,
    /** Set while the camera is asked over Bluetooth to turn on its Wi-Fi. */
    val bluetooth: BluetoothStep? = null,
    val phoneIp: String? = null,
    val ftpPort: Int = 0,
    val ftpUser: String = "",
    val serverError: String? = null,
    val cameraConnected: Boolean = false,
    val uploading: File? = null,
    val uploadedBytes: Long = 0,
    val received: Int = 0,
    val lastName: String? = null,
    val lastUri: Uri? = null,
    val log: List<String> = emptyList(),
) {
    /** What the Receive photos switch shows. */
    val receiving: Boolean get() = running && !onlyPast
}

/** Shared between the service (which writes) and the activity (which displays). */
object BridgeState {
    private const val MAX_LOG_LINES = 20
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    fun update(change: (UiState) -> UiState) = _state.update(change)

    /** With [replacing], the last line makes way if it starts with that. For something that counts up. */
    fun log(message: String, replacing: String? = null) {
        val line = "${LocalTime.now().format(clock)}  $message"
        _state.update {
            val same = replacing != null && it.log.lastOrNull()?.substringAfter("  ")?.startsWith(replacing) == true
            it.copy(log = ((if (same) it.log.dropLast(1) else it.log) + line).takeLast(MAX_LOG_LINES))
        }
    }
}
