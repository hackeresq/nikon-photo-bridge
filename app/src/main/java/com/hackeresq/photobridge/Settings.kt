package com.hackeresq.photobridge

import android.content.Context
import androidx.core.content.edit

/** A Wi-Fi network the camera hosts, with where it was last seen. */
data class CameraNetwork(
    val ssid: String,
    val key: String,
    val wpa3: Boolean = false,
    val bssid: String? = null,
    val frequency: Int = 0,
)

data class Settings(
    val manageWifi: Boolean = true,
    val ssid: String = "",
    val wifiKey: String = "",
    val wpa3: Boolean = false,
    val bssid: String? = null,
    /** Channel the camera was last seen on, in MHz. 0 when unknown. */
    val frequency: Int = 0,
    /**
     * The network the camera starts when asked over Bluetooth. It has another name than the one
     * started from the camera's menu, and the camera sends its details itself.
     */
    val bluetoothNetwork: CameraNetwork? = null,
    /** The camera used [bluetoothNetwork] last. */
    val bluetoothNetworkLast: Boolean = false,
    /** Receive photos over FTP instead of fetching them from the camera. */
    val useFtp: Boolean = false,
    val ftpUser: String = "NIKON",
    val ftpPassword: String = "",
    val ftpPort: Int = 12345,
    /** Not needed for FTP: the camera's address when the app does not manage Wi-Fi. */
    val cameraAddress: String = "",
    /** One of [STORAGE_BASES], the shared folders Android lets apps save photos in. */
    val storageBase: String = DCIM,
    val storageFolder: String = "Nikon",
    val skipInstructions: Boolean = false,
    /** The user turns on the camera's Wi-Fi themselves, so do not suggest pairing. */
    val skipPairing: Boolean = false,
    /** The setup guide was finished or skipped. */
    val setupDone: Boolean = false,
    /** Setup was finished but no photo has arrived since, so the camera may still need setting up. */
    val awaitingFirstPhoto: Boolean = false,
    /** Connect to the camera over Bluetooth when the app opens, and send it the phone's location. */
    val shareLocation: Boolean = true,
    /** Set the camera's clock from the phone when they connect over Bluetooth. */
    val setClock: Boolean = true,
    /** Also share the location while the app is closed. See CameraWatch. */
    val backgroundSharing: Boolean = false,
    /** Add the phone's location to received JPEGs. */
    val tagLocation: Boolean = false,
) {
    /** The folder photos are saved in, relative to the phone's shared storage. */
    val photoFolder: String get() = "$storageBase/$storageFolder"

    /** True on a fresh install. Phones set up before the guide existed do not need it. */
    val needsSetup: Boolean get() = !setupDone && ssid.isBlank() && ftpPassword.isBlank()

    /** The networks the camera may be hosting for the app to connect directly, the likeliest first. */
    fun directNetworks(): List<CameraNetwork> {
        val all = listOfNotNull(bluetoothNetwork, ftpNetwork()).filter { it.ssid.isNotBlank() }.distinctBy { it.ssid }
        return if (bluetoothNetworkLast) all else all.reversed()
    }

    /** The network from the settings screen, the only one the camera uses for FTP. */
    fun ftpNetwork() = CameraNetwork(ssid, wifiKey, wpa3, bssid, frequency)

    fun transferProblem(): String? = if (useFtp) ftpProblem() ?: wifiProblem() else remoteProblem()

    fun ftpProblem(): String? = when {
        ftpUser.isBlank() -> "Enter an FTP username"
        ftpPassword.isBlank() -> "Enter an FTP password"
        else -> portProblem(ftpPort)
    }

    fun remoteProblem(): String? = when {
        !manageWifi && !IPV4.matches(cameraAddress) -> "Enter the camera's IP address, such as 192.168.1.1"
        else -> wifiProblem()
    }

    fun wifiProblem(): String? = when {
        manageWifi && ssid.isBlank() -> "Enter the camera's Wi-Fi name, or turn off automatic Wi-Fi"
        manageWifi && wifiKey.length < 8 -> "The camera's Wi-Fi key must be at least 8 characters"
        else -> null
    }

    companion object {
        private const val PREFS = "settings"
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        const val DCIM = "DCIM"
        const val PICTURES = "Pictures"
        val STORAGE_BASES = listOf(DCIM, PICTURES)

        fun portProblem(port: Int?): String? =
            if (port == null || port !in 1024..65535) "FTP port must be between 1024 and 65535" else null

        fun folderProblem(name: String): String? = when {
            name.isBlank() -> "Enter a folder name"
            name.startsWith(".") -> "Folder names cannot start with a dot"
            name.length > 100 -> "Use a shorter name"
            name.any { it in "/\\:*?\"<>|" || it.isISOControl() } -> "Folder names cannot contain / \\ : * ? \" < > |"
            else -> null
        }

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
                bluetoothNetwork = p.getString("btSsid", null)?.let {
                    CameraNetwork(
                        it, p.getString("btKey", "")!!, p.getBoolean("btWpa3", false),
                        p.getString("btBssid", null), p.getInt("btFrequency", 0),
                    )
                },
                bluetoothNetworkLast = p.getBoolean("btLast", d.bluetoothNetworkLast),
                useFtp = p.getBoolean("useFtp", d.useFtp),
                ftpUser = p.getString("ftpUser", d.ftpUser)!!,
                ftpPassword = p.getString("ftpPassword", d.ftpPassword)!!,
                ftpPort = p.getInt("ftpPort", d.ftpPort),
                cameraAddress = p.getString("cameraAddress", d.cameraAddress)!!,
                storageBase = p.getString("storageBase", d.storageBase)!!.takeIf { it in STORAGE_BASES } ?: d.storageBase,
                storageFolder = p.getString("storageFolder", d.storageFolder)!!,
                skipInstructions = p.getBoolean("skipInstructions", d.skipInstructions),
                skipPairing = p.getBoolean("skipPairing", d.skipPairing),
                setupDone = p.getBoolean("setupDone", d.setupDone),
                awaitingFirstPhoto = p.getBoolean("awaitingFirstPhoto", d.awaitingFirstPhoto),
                shareLocation = p.getBoolean("shareLocation", d.shareLocation),
                setClock = p.getBoolean("setClock", d.setClock),
                backgroundSharing = p.getBoolean("backgroundSharing", d.backgroundSharing),
                tagLocation = p.getBoolean("tagLocation", d.tagLocation),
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
                putString("btSsid", s.bluetoothNetwork?.ssid)
                putString("btKey", s.bluetoothNetwork?.key)
                putBoolean("btWpa3", s.bluetoothNetwork?.wpa3 == true)
                putString("btBssid", s.bluetoothNetwork?.bssid)
                putInt("btFrequency", s.bluetoothNetwork?.frequency ?: 0)
                putBoolean("btLast", s.bluetoothNetworkLast)
                putBoolean("useFtp", s.useFtp)
                putString("ftpUser", s.ftpUser)
                putString("ftpPassword", s.ftpPassword)
                putInt("ftpPort", s.ftpPort)
                putString("cameraAddress", s.cameraAddress)
                putString("storageBase", s.storageBase)
                putString("storageFolder", s.storageFolder)
                putBoolean("skipInstructions", s.skipInstructions)
                putBoolean("skipPairing", s.skipPairing)
                putBoolean("setupDone", s.setupDone)
                putBoolean("awaitingFirstPhoto", s.awaitingFirstPhoto)
                putBoolean("shareLocation", s.shareLocation)
                putBoolean("setClock", s.setClock)
                putBoolean("backgroundSharing", s.backgroundSharing)
                putBoolean("tagLocation", s.tagLocation)
            }
        }

        /** Remembers the camera's access point and channel so later joins are quicker. */
        fun rememberAccessPoint(context: Context, ssid: String, bssid: String?, frequency: Int) {
            val current = load(context)
            var updated = current.copy(bluetoothNetworkLast = current.bluetoothNetwork?.ssid == ssid)
            if (current.ssid == ssid) {
                updated = updated.copy(
                    bssid = bssid ?: current.bssid,
                    frequency = if (frequency > 0) frequency else current.frequency,
                )
            }
            current.bluetoothNetwork?.takeIf { it.ssid == ssid }?.let {
                updated = updated.copy(
                    bluetoothNetwork = it.copy(
                        bssid = bssid ?: it.bssid,
                        frequency = if (frequency > 0) frequency else it.frequency,
                    ),
                )
            }
            if (updated != current) save(context, updated)
        }

        /** Remembers the network the camera is about to start because it was asked to over Bluetooth. */
        fun rememberBluetoothNetwork(context: Context, network: CameraNetwork) {
            val current = load(context)
            val known = current.directNetworks().firstOrNull { it.ssid == network.ssid }
            save(
                context,
                current.copy(
                    bluetoothNetwork = network.copy(bssid = known?.bssid, frequency = known?.frequency ?: 0),
                    bluetoothNetworkLast = true,
                ),
            )
        }
    }
}
