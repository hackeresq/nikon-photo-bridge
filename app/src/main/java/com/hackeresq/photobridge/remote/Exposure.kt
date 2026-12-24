package com.hackeresq.photobridge.remote

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** [names] are what libgphoto2 calls it, the best one first. */
enum class ExposureSetting(vararg val names: String) {
    SHUTTER("shutterspeed2", "shutterspeed"),
    APERTURE("f-number"),
    ISO("iso"),
    COMPENSATION("exposurecompensation");

    /** How a photographer would write [value]. */
    fun format(value: String): String = when (this) {
        SHUTTER -> shutter(value)
        COMPENSATION -> value.toDoubleOrNull()?.let { ev ->
            if (abs(ev) < 0.05) "0" else String.format(Locale.US, "%+.1f", ev)
        } ?: value
        else -> value
    }

    /** The camera gives seconds as a fraction, such as 1/250, 10/25 or 13/10, or as a whole number. */
    private fun shutter(value: String): String {
        val parts = value.split("/").map { it.toIntOrNull() ?: return value }
        val seconds = parts[0].toDouble() / (parts.getOrNull(1) ?: 1)
        return when {
            parts.size == 2 && parts[0] == 1 -> value
            seconds <= 0 -> value
            seconds < 0.3 -> "1/${(1 / seconds).roundToInt()}"
            seconds == seconds.roundToInt().toDouble() -> "${seconds.roundToInt()}\""
            else -> String.format(Locale.US, "%.1f\"", seconds)
        }
    }
}

/** What a setting is at, and what it can be changed to. Nothing if the camera decides, as with aperture in S. */
data class ExposureValue(val name: String, val current: String, val choices: List<String>) {
    companion object {
        // Holding the shutter open needs a second press, which remote control does not do.
        private val UNUSABLE = setOf("", "Bulb", "Time", "x 200")

        /** [answer] is the current value, whether it can be changed, and then all choices. */
        fun from(name: String, answer: List<String>) = ExposureValue(
            name, answer[0], if (answer[1] == "1") answer.drop(2).filterNot { it in UNUSABLE } else emptyList(),
        )
    }
}
