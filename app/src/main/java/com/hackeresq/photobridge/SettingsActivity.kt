package com.hackeresq.photobridge

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hackeresq.photobridge.databinding.ActivitySettingsBinding

/** Edits everything the app remembers. Changes are saved when leaving the page. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val wifiPicker = WifiPicker(this, ::useNetwork)
    private var pickedNetwork: NearbyNetwork? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.padForSystemBars()

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.activeNote.visibility = if (BridgeState.state.value.running) View.VISIBLE else View.GONE
        binding.pickWifi.setOnClickListener { wifiPicker.choose() }
        binding.licenses.setOnClickListener { showLicenses() }
        binding.openFolder.setOnClickListener { openFolder() }

        binding.manageWifi.setOnCheckedChangeListener { _, _ -> showWifiFields() }
        binding.ftpPort.doAfterTextChanged {
            binding.ftpPortLayout.error = Settings.portProblem(it.toString().toIntOrNull())
        }
        binding.storageFolder.doAfterTextChanged { showStorageResult() }
        binding.storageBase.addOnButtonCheckedListener { _, _, checked -> if (checked) showStorageResult() }

        // After a rotation the fields restore themselves, including anything not saved yet.
        if (savedInstanceState == null) show(Settings.load(this))
        showWifiFields()
    }

    override fun onPause() {
        super.onPause()
        Settings.save(this, read())
    }

    override fun onDestroy() {
        wifiPicker.close()
        super.onDestroy()
    }

    private fun useNetwork(network: NearbyNetwork) = with(binding) {
        pickedNetwork = network
        if (ssid.text.toString() != network.ssid) wifiKey.setText("")
        ssid.setText(network.ssid)
        wpa3.isChecked = network.wpa3Only
        if (wifiKey.text.isNullOrEmpty()) wifiKey.requestFocus()
    }

    private fun show(s: Settings) = with(binding) {
        manageWifi.isChecked = s.manageWifi
        ssid.setText(s.ssid)
        wifiKey.setText(s.wifiKey)
        wpa3.isChecked = s.wpa3
        cameraAddress.setText(s.cameraAddress)
        ftpUser.setText(s.ftpUser)
        ftpPassword.setText(s.ftpPassword)
        ftpPort.setText(s.ftpPort.toString())
        storageBase.check(if (s.storageBase == Settings.PICTURES) R.id.basePictures else R.id.baseDcim)
        storageFolder.setText(s.storageFolder)
        skipInstructions.isChecked = s.skipInstructions
    }

    /** What is on screen. Fields showing an error keep their last saved value. */
    private fun read(): Settings {
        val saved = Settings.load(this)
        val ssid = binding.ssid.text.toString().trim()
        val picked = pickedNetwork?.takeIf { it.ssid == ssid }
        val known = saved.takeIf { it.ssid == ssid }
        val port = binding.ftpPort.text.toString().toIntOrNull()
        val folder = binding.storageFolder.text.toString().trim()
        return saved.copy(
            manageWifi = binding.manageWifi.isChecked,
            ssid = ssid,
            wifiKey = binding.wifiKey.text.toString(),
            wpa3 = binding.wpa3.isChecked,
            bssid = picked?.bssid ?: known?.bssid,
            frequency = picked?.frequency ?: known?.frequency ?: 0,
            cameraAddress = binding.cameraAddress.text.toString().trim(),
            ftpUser = binding.ftpUser.text.toString().trim(),
            ftpPassword = binding.ftpPassword.text.toString(),
            ftpPort = port?.takeIf { Settings.portProblem(it) == null } ?: saved.ftpPort,
            storageBase = selectedBase(),
            storageFolder = folder.takeIf { Settings.folderProblem(it) == null } ?: saved.storageFolder,
            skipInstructions = binding.skipInstructions.isChecked,
        )
    }

    private fun selectedBase() =
        if (binding.storageBase.checkedButtonId == R.id.basePictures) Settings.PICTURES else Settings.DCIM

    private fun showWifiFields() = with(binding) {
        val managed = manageWifi.isChecked
        pickWifi.isEnabled = managed
        ssidLayout.isEnabled = managed
        wifiKeyLayout.isEnabled = managed
        wpa3.isEnabled = managed
        // Only remote control needs this, and only when the app cannot work it out itself.
        cameraAddressLayout.visibility = if (managed) View.GONE else View.VISIBLE
    }

    private fun showStorageResult() = with(binding) {
        val folder = storageFolder.text.toString().trim()
        val problem = Settings.folderProblem(folder)
        storageFolderLayout.error = problem
        if (problem == null) {
            storageFolderLayout.helperText = getString(R.string.storage_result, "${selectedBase()}/$folder")
        }
    }

    private fun openFolder() {
        val folder = read().photoFolder
        if (!PhotoFolder.open(this, folder)) {
            Toast.makeText(this, getString(R.string.no_file_manager, folder), Toast.LENGTH_LONG).show()
        }
    }

    private fun showLicenses() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.licenses)
            .setMessage(assets.open("licenses.txt").bufferedReader().use { it.readText() })
            .setPositiveButton(R.string.close, null)
            .show()
    }
}
