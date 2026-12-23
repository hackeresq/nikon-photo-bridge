package com.hackeresq.photobridge

import android.content.Context
import androidx.core.content.edit

data class Settings(
    val manageWifi: Boolean = true,
    val ssid: String = "",
    val wifiKey: String = "",
    val wpa3: Boolean = false,
    val bssid: String? = null,
    /** Channel the camera was last seen on, in MHz. 0 when unknown. */
    val frequency: Int = 0,
    val ftpUser: String = "nikon",
    val ftpPassword: String = "",
    val ftpPort: Int = 12345,
) {
    fun problem(): String? = when {
        ftpUser.isBlank() -> "Enter an FTP username"
        ftpPassword.isBlank() -> "Enter an FTP password"
        ftpPort !in 1024..65535 -> "FTP port must be between 1024 and 65535"
        manageWifi && ssid.isBlank() -> "Enter the camera's Wi-Fi name, or turn off automatic Wi-Fi"
        manageWifi && wifiKey.length < 8 -> "The camera's Wi-Fi key must be at least 8 characters"
        else -> null
    }

    companion object {
        private const val PREFS = "settings"

        fun load(context: Context): Settings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = Settings()
            return Settings(
                manageWifi = p.getBoolean("manageWifi", d.manageWifi),
                ssid = p.getString("ssid", d.ssid)!!,
                wifiKey = p.getString("wifiKey", d.wifiKey)!!,
                wpa3 = p.getBoolean("wpa3", d.wpa3),
                bssid = p.getString("bssid", null),
                frequency = p.getInt("frequency", 0),
                ftpUser = p.getString("ftpUser", d.ftpUser)!!,
                ftpPassword = p.getString("ftpPassword", d.ftpPassword)!!,
                ftpPort = p.getInt("ftpPort", d.ftpPort),
            )
        }

        fun save(context: Context, s: Settings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putBoolean("manageWifi", s.manageWifi)
                putString("ssid", s.ssid)
                putString("wifiKey", s.wifiKey)
                putBoolean("wpa3", s.wpa3)
                putString("bssid", s.bssid)
                putInt("frequency", s.frequency)
                putString("ftpUser", s.ftpUser)
                putString("ftpPassword", s.ftpPassword)
                putInt("ftpPort", s.ftpPort)
            }
        }

        /** Remembers the camera's access point and channel so later joins are quicker. */
        fun rememberAccessPoint(context: Context, ssid: String, bssid: String?, frequency: Int) {
            val current = load(context)
            if (current.ssid != ssid) return
            val updated = current.copy(
                bssid = bssid ?: current.bssid,
                frequency = if (frequency > 0) frequency else current.frequency,
            )
            if (updated != current) save(context, updated)
        }
    }
}
