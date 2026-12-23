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
    /** Remote mode only: the camera's address when the app does not manage Wi-Fi. */
    val cameraAddress: String = "",
) {
    /** The camera uses a separate network and key for each kind of connection. */
    enum class Profile(val prefs: String) { TRANSFER("settings"), REMOTE("remote") }

    fun transferProblem(): String? = when {
        ftpUser.isBlank() -> "Enter an FTP username"
        ftpPassword.isBlank() -> "Enter an FTP password"
        ftpPort !in 1024..65535 -> "FTP port must be between 1024 and 65535"
        else -> wifiProblem()
    }

    fun remoteProblem(): String? = when {
        !manageWifi && !IPV4.matches(cameraAddress) -> "Enter the camera's IP address, such as 192.168.1.1"
        else -> wifiProblem()
    }

    private fun wifiProblem(): String? = when {
        manageWifi && ssid.isBlank() -> "Enter the camera's Wi-Fi name, or turn off automatic Wi-Fi"
        manageWifi && wifiKey.length < 8 -> "The camera's Wi-Fi key must be at least 8 characters"
        else -> null
    }

    companion object {
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        fun load(context: Context, profile: Profile = Profile.TRANSFER): Settings {
            val p = context.getSharedPreferences(profile.prefs, Context.MODE_PRIVATE)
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
                cameraAddress = p.getString("cameraAddress", d.cameraAddress)!!,
            )
        }

        fun save(context: Context, s: Settings, profile: Profile = Profile.TRANSFER) {
            context.getSharedPreferences(profile.prefs, Context.MODE_PRIVATE).edit {
                putBoolean("manageWifi", s.manageWifi)
                putString("ssid", s.ssid)
                putString("wifiKey", s.wifiKey)
                putBoolean("wpa3", s.wpa3)
                putString("bssid", s.bssid)
                putInt("frequency", s.frequency)
                putString("ftpUser", s.ftpUser)
                putString("ftpPassword", s.ftpPassword)
                putInt("ftpPort", s.ftpPort)
                putString("cameraAddress", s.cameraAddress)
            }
        }

        /** Remembers the camera's access point and channel so later joins are quicker. */
        fun rememberAccessPoint(context: Context, profile: Profile, ssid: String, bssid: String?, frequency: Int) {
            val current = load(context, profile)
            if (current.ssid != ssid) return
            val updated = current.copy(
                bssid = bssid ?: current.bssid,
                frequency = if (frequency > 0) frequency else current.frequency,
            )
            if (updated != current) save(context, updated, profile)
        }
    }
}
