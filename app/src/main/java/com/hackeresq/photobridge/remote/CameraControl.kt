package com.hackeresq.photobridge.remote

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class RemotePhase { OFF, JOINING_WIFI, CONNECTING, LIVE, TAKING_PHOTO, COPYING, DISCONNECTING }

data class RemoteState(
    val phase: RemotePhase = RemotePhase.OFF,
    val message: String? = null,
    val connectLog: String? = null,
    /** Seconds left on the self-timer, or null when it is not running. */
    val countdown: Int? = null,
    /** Off means the camera's own buttons work and the app copies whatever they take. */
    val liveView: Boolean = true,
)

/** A spot the user tapped. [x] and [y] run from 0 to 1 across the live view picture. */
data class FocusTap(val x: Float, val y: Float, val result: Result = Result.WORKING) {
    enum class Result { WORKING, FOCUSED, FAILED }
}

/** Connects the remote control screen to the camera session, which runs in the bridge service. */
object CameraControl {
    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state

    val frame = MutableStateFlow<Bitmap?>(null)
    val focus = MutableStateFlow<FocusTap?>(null)

    /** The live view switch. It only counts while the remote control screen is open. */
    @Volatile var liveViewChosen = true
    @Volatile var screenOpen = false
    @Volatile var focusFirst = true
    val wantsLiveView: Boolean get() = screenOpen && liveViewChosen

    val shutterPressed = AtomicBoolean(false)
    val pendingFocus = AtomicReference<FocusTap?>(null)

    /** Only known during live view. Without it the camera's own dials work, and are the ones to use. */
    val exposure = MutableStateFlow<Map<ExposureSetting, ExposureValue>>(emptyMap())
    val pendingExposure = AtomicReference<Pair<ExposureSetting, String>?>(null)

    fun update(change: (RemoteState) -> RemoteState) = _state.update(change)

    /** Once disconnecting has begun, progress from the session no longer changes that. */
    fun setPhase(phase: RemotePhase, message: (RemoteState) -> String? = { it.message }) = update {
        if (it.phase == RemotePhase.DISCONNECTING) it else it.copy(phase = phase, message = message(it))
    }

    fun begin(phase: RemotePhase) {
        shutterPressed.set(false)
        clearPicture()
        _state.value = RemoteState(phase)
    }

    fun clearPicture() {
        pendingFocus.set(null)
        frame.value = null
        focus.value = null
        pendingExposure.set(null)
        exposure.value = emptyMap()
    }

    /** The camera and its Wi-Fi have been let go. Does nothing if a new connection has begun. */
    fun closed() = update { if (it.phase == RemotePhase.DISCONNECTING) RemoteState() else it }
}
