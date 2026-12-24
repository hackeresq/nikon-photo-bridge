package com.hackeresq.photobridge

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import com.hackeresq.photobridge.location.PairingStore

/** Numbered instructions that show which step the user is on. */
object Guide {
    /** Steps before [current] are marked as done and the current one is bold. */
    fun format(steps: List<String>, current: Int): CharSequence = SpannableStringBuilder().apply {
        steps.forEachIndexed { index, step ->
            if (index > 0) append("\n\n")
            val start = length
            append(line(index, step, current))
            if (index == current) {
                setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** While connecting. With a paired camera the app does the steps before [current] itself, so they are left out. */
    fun connecting(context: Context, direct: Boolean, current: Int): CharSequence {
        val steps = context.resources.getStringArray(if (direct) R.array.remote_steps else R.array.transfer_steps).toList()
        return if (direct && PairingStore(context).paired) steps[current] else format(steps, current)
    }

    internal fun line(index: Int, step: String, current: Int): String =
        if (index < current) "${index + 1}. $step (done)" else "${index + 1}. $step"

    /** Which of the steps between finishing setup and the first photo the user is on. */
    fun firstPhotoStep(state: UiState): Int? = when {
        state.serverError != null -> null
        !state.running -> 0
        state.cameraConnected -> 3
        state.wifi == WifiStatus.SEARCHING || state.wifi == WifiStatus.RESTING -> 1
        else -> 2
    }

    /** Which of the steps for the chosen way of transferring the user is on, or null once the camera is connected. */
    fun transferStep(state: UiState): Int? = when {
        !state.running || state.cameraConnected || state.serverError != null -> null
        state.wifi == WifiStatus.SEARCHING || state.wifi == WifiStatus.RESTING -> if (state.direct) 3 else 0
        else -> if (state.direct) 4 else 2
    }
}
