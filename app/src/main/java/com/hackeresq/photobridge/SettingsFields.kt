package com.hackeresq.photobridge

import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.hackeresq.photobridge.databinding.FieldsFtpBinding
import com.hackeresq.photobridge.databinding.FieldsWifiBinding

/**
 * The Wi-Fi fields, shared by settings and the setup guide. Create it while the activity is
 * being constructed, then call [attach] once its views exist.
 */
class WifiFields(activity: AppCompatActivity) {
    private lateinit var binding: FieldsWifiBinding
    private val picker = WifiPicker(activity, ::useNetwork)
    private var picked: NearbyNetwork? = null

    fun attach(views: FieldsWifiBinding) {
        binding = views
        binding.pickWifi.setOnClickListener { picker.choose() }
        binding.manageWifi.setOnCheckedChangeListener { _, _ -> updateAvailability() }
        updateAvailability()
    }

    fun close() = picker.close()

    fun show(s: Settings) = with(binding) {
        manageWifi.isChecked = s.manageWifi
        ssid.setText(s.ssid)
        wifiKey.setText(s.wifiKey)
        wpa3.isChecked = s.wpa3
        cameraAddress.setText(s.cameraAddress)
    }

    /** [saved] with what is on screen filled in. */
    fun readInto(saved: Settings): Settings {
        val ssid = binding.ssid.text.toString().trim()
        val pickedNow = picked?.takeIf { it.ssid == ssid }
        val known = saved.takeIf { it.ssid == ssid }
        return saved.copy(
            manageWifi = binding.manageWifi.isChecked,
            ssid = ssid,
            wifiKey = binding.wifiKey.text.toString(),
            wpa3 = binding.wpa3.isChecked,
            bssid = pickedNow?.bssid ?: known?.bssid,
            frequency = pickedNow?.frequency ?: known?.frequency ?: 0,
            cameraAddress = binding.cameraAddress.text.toString().trim(),
        )
    }

    private fun useNetwork(network: NearbyNetwork) = with(binding) {
        picked = network
        if (ssid.text.toString() != network.ssid) wifiKey.setText("")
        ssid.setText(network.ssid)
        wpa3.isChecked = network.wpa3Only
        if (wifiKey.text.isNullOrEmpty()) wifiKey.requestFocus()
    }

    /** Also needed after a rotation, as the switch may restore itself without a change event. */
    fun updateAvailability() = with(binding) {
        val managed = manageWifi.isChecked
        pickWifi.isEnabled = managed
        ssidLayout.isEnabled = managed
        wifiKeyLayout.isEnabled = managed
        wpa3.isEnabled = managed
        // Only remote control needs this, and only when the app cannot work it out itself.
        cameraAddressLayout.visibility = if (managed) View.GONE else View.VISIBLE
    }
}

/** The FTP login fields, shared by settings and the setup guide. */
class FtpFields(private val binding: FieldsFtpBinding) {
    init {
        binding.ftpPort.doAfterTextChanged { binding.ftpPortLayout.error = Settings.portProblem(port()) }
    }

    fun show(s: Settings) = with(binding) {
        ftpUser.setText(s.ftpUser)
        ftpPassword.setText(s.ftpPassword)
        ftpPort.setText(s.ftpPort.toString())
    }

    /** [saved] with what is on screen filled in. An invalid port becomes 0. */
    fun readInto(saved: Settings) = saved.copy(
        ftpUser = binding.ftpUser.text.toString().trim(),
        ftpPassword = binding.ftpPassword.text.toString(),
        ftpPort = port()?.takeIf { Settings.portProblem(it) == null } ?: 0,
    )

    private fun port() = binding.ftpPort.text.toString().toIntOrNull()
}
