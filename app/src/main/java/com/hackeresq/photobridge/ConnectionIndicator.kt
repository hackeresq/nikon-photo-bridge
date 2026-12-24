package com.hackeresq.photobridge

import android.content.res.ColorStateList
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.color.MaterialColors
import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState
import kotlinx.coroutines.flow.MutableStateFlow

/** How full the camera's battery is, as it last said over Bluetooth or Wi-Fi. Null if it did not. */
object CameraBattery {
    val percent = MutableStateFlow<Int?>(null)
}

/** What the indicator next to the settings button shows. */
data class CameraLinkStatus(val kind: Kind, val active: Boolean, val battery: Int?) {
    enum class Kind(@param:DrawableRes val icon: Int, val label: String) {
        NONE(R.drawable.ic_camera, "Not connected to the camera"),
        BLUETOOTH(R.drawable.ic_bluetooth, "Bluetooth"),
        WIFI(R.drawable.ic_wifi, "Wi-Fi"),
    }

    val description: String
        get() = when {
            kind == Kind.NONE -> kind.label
            !active -> "Connecting to the camera over ${kind.label}"
            battery == null -> "Connected to the camera over ${kind.label}"
            else -> "Connected to the camera over ${kind.label}. Camera battery: $battery%"
        }

    companion object {
        fun of(bridge: UiState, share: ShareState, battery: Int?): CameraLinkStatus {
            val sharing = share.phase != SharePhase.OFF && !share.pairOnly
            val kind = when {
                bridge.running -> Kind.WIFI
                sharing -> Kind.BLUETOOTH
                else -> Kind.NONE
            }
            val active = when (kind) {
                // With FTP the camera only logs in to send photos, and does not tell its battery level.
                Kind.WIFI -> bridge.cameraConnected || (!bridge.direct && bridge.wifi == WifiStatus.CONNECTED)
                Kind.BLUETOOTH -> share.connected
                Kind.NONE -> false
            }
            val known = active && (kind == Kind.BLUETOOTH || bridge.direct)
            return CameraLinkStatus(kind, active, battery.takeIf { known })
        }
    }
}

/** Green while connected, grey otherwise. Tapping it says the same in words. */
fun TextView.show(status: CameraLinkStatus) {
    val color = if (status.active) {
        ContextCompat.getColor(context, R.color.connected)
    } else {
        MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutline)
    }
    text = status.battery?.let { "$it%" }.orEmpty()
    setTextColor(color)
    val batteryIcon = if (status.battery != null) R.drawable.ic_battery else 0
    setCompoundDrawablesRelativeWithIntrinsicBounds(status.kind.icon, 0, batteryIcon, 0)
    TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(color))
    contentDescription = status.description
    setOnClickListener { Toast.makeText(context, status.description, Toast.LENGTH_LONG).show() }
}
