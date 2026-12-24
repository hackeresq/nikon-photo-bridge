package com.hackeresq.photobridge.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the remote control screen can ask of the camera. The connection itself is the bridge's. */
class RemoteViewModel : ViewModel() {
    private val control = CameraControl
    val state: StateFlow<RemoteState> = control.state

    /** Self-timer in seconds, 0 for none. */
    var timerSeconds = 0
    private var timer: Job? = null

    /** Whether the phone's volume buttons should take photos right now. */
    val usesShutterButtons: Boolean
        get() = control.screenOpen &&
            state.value.phase in setOf(RemotePhase.LIVE, RemotePhase.TAKING_PHOTO, RemotePhase.COPYING)

    /** Takes a photo, after the self-timer if one is set. Pressing again meanwhile cancels it. */
    fun takePhoto() {
        val now = state.value
        when {
            now.phase != RemotePhase.LIVE -> return
            now.countdown != null -> stopTimer()
            timerSeconds == 0 -> control.shutterPressed.set(true)
            else -> timer = viewModelScope.launch {
                for (left in timerSeconds downTo 1) {
                    control.update { it.copy(countdown = left) }
                    delay(1_000)
                }
                control.update { it.copy(countdown = null) }
                control.shutterPressed.set(true)
            }
        }
    }

    fun stopTimer() {
        timer?.cancel()
        timer = null
        control.update { it.copy(countdown = null) }
    }

    fun changeExposure(setting: ExposureSetting, choice: String) {
        val value = control.exposure.value[setting] ?: return
        if (choice == value.current || choice !in value.choices) return
        control.pendingExposure.set(setting to choice)
        control.exposure.update { it + (setting to value.copy(current = choice)) }
    }

    fun focusAt(x: Float, y: Float) {
        if (state.value.phase != RemotePhase.LIVE || !state.value.liveView) return
        val tap = FocusTap(x, y)
        control.focus.value = tap
        control.pendingFocus.set(tap)
    }
}
